# start-bionic-hidden.ps1
# Startup helper: start Bionic with the Harness Remote debug port (9222) and keep its window
# minimized (still on the taskbar, one click to restore) instead of popping up full screen.
# If Bionic is already running (for example its own login item started it), it is only minimized.
# Electron can re-show its window once it finishes loading, so this keeps minimizing for 45 s.
$exe = 'C:\Users\Kyle\AppData\Local\Programs\Bionic\Bionic.exe'
$log = Join-Path $env:USERPROFILE '.harness-remote\startup.log'
function Log($m) { try { Add-Content -Path $log -Value ("{0} bionic: {1}" -f (Get-Date -Format s), $m) } catch {} }

$code = @'
using System; using System.Runtime.InteropServices;
public class HrWin {
  [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr h, int c);
  [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] public static extern bool IsIconic(IntPtr h);
}
'@
Add-Type -TypeDefinition $code

if (Get-Process Bionic -ErrorAction SilentlyContinue) {
  Log 'already running; minimizing only'
} else {
  Start-Process -FilePath $exe -ArgumentList '--remote-debugging-port=9222' -WindowStyle Minimized
  Log 'started with --remote-debugging-port=9222'
}

# Bionic guard (bionic-driver.mjs --guard): chats used in the Bionic window get the same command policy as
# phone chats (normal commands run at once; only risky or destructive ones ask). One instance; waits for Bionic.
$node = (Get-Command node -ErrorAction SilentlyContinue).Source
$driver = Join-Path (Split-Path -Parent $MyInvocation.MyCommand.Path) 'bionic-driver.mjs'
if ($node -and (Test-Path $driver)) {
  Start-Process -FilePath $node -ArgumentList ('"{0}"' -f $driver), '--guard' -WindowStyle Hidden
  Log 'guard started (log: bionic-guard.log)'
} else {
  Log 'guard not started: node or bionic-driver.mjs missing'
}

$deadline = (Get-Date).AddSeconds(45)
$minimized = 0
while ((Get-Date) -lt $deadline) {
  foreach ($p in (Get-Process Bionic -ErrorAction SilentlyContinue)) {
    $h = $p.MainWindowHandle
    if ($h -ne [IntPtr]::Zero -and [HrWin]::IsWindowVisible($h) -and -not [HrWin]::IsIconic($h)) {
      [HrWin]::ShowWindow($h, 6) | Out-Null   # SW_MINIMIZE
      $minimized++
    }
  }
  Start-Sleep -Milliseconds 500
}
Log ("done; minimize calls: {0}" -f $minimized)
exit 0
