# start-bionic-hidden.ps1
# Startup helper: start Bionic with the Harness Remote debug port (9223) with NO visible window.
# - Launch goes through launch-bionic-hidden.vbs (initial window state SW_HIDE).
# - Safety guard: for 45 s after start, any main window that becomes visible is HIDDEN
#   (removed from the taskbar, not left minimized) unless the user is actively using it
#   (window is in the foreground).
# - Clicking the desktop Bionic icon (bionic-show.ps1) brings the window up on demand.
$exe = 'C:\Users\Kyle\AppData\Local\Programs\Bionic\Bionic.exe'
$dir = Split-Path -Parent $MyInvocation.MyCommand.Path; $root = Split-Path -Parent $dir
$launcher = Join-Path $dir 'launch-bionic-hidden.vbs'
$wscript = Join-Path $env:SystemRoot 'System32\wscript.exe'
$log = Join-Path $env:USERPROFILE '.harness-remote\startup.log'
function Log($m) { try { Add-Content -Path $log -Value ("{0} bionic: {1}" -f (Get-Date -Format s), $m) } catch {} }

$code = @'
using System; using System.Text; using System.Collections; using System.Runtime.InteropServices;
public class HrHide {
  public delegate bool EnumProc(IntPtr h, IntPtr l);
  [DllImport("user32.dll")] public static extern bool EnumWindows(EnumProc cb, IntPtr l);
  [DllImport("user32.dll")] public static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr h, int c);
  [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] public static extern bool IsIconic(IntPtr h);
  [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
  [DllImport("user32.dll")] public static extern bool SetWindowPos(IntPtr h, IntPtr after, int x, int y, int cx, int cy, uint flags);
  [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
  // Title AND owning process: other windows can be titled "Bionic" (e.g. File Explorer on the install folder).
  static bool IsBionicProcess(IntPtr h) {
    try {
      uint pid; GetWindowThreadProcessId(h, out pid);
      if (pid == 0) return false;
      using (var p = System.Diagnostics.Process.GetProcessById((int)pid))
        return string.Equals(p.ProcessName, "Bionic", StringComparison.OrdinalIgnoreCase);
    } catch { return false; }
  }
  public static IntPtr FindMain() {
    IntPtr found = IntPtr.Zero;
    EnumWindows((h, l) => {
      var sb = new StringBuilder(256); GetWindowText(h, sb, 256);
      if (sb.ToString() == "Bionic" && IsBionicProcess(h)) found = h;
      return true;
    }, IntPtr.Zero);
    return found;
  }
}
'@
Add-Type -TypeDefinition $code

$existing = Get-Process Bionic -ErrorAction SilentlyContinue
if ($existing) {
  Log 'already running; nothing to start'
} else {
  Start-Process -FilePath $wscript -ArgumentList ('"{0}"' -f $launcher)
  Log 'started hidden via launch-bionic-hidden.vbs (port 9223)'
}

# Bionic guard (bionic-driver.mjs --guard): chats used in the Bionic window get the same command policy as
# phone chats (normal commands run at once; only risky or destructive ones ask). One instance; waits for Bionic.
$node = (Get-Command node -ErrorAction SilentlyContinue).Source
$driver = Join-Path $root 'bionic-driver.mjs'
if ($node -and (Test-Path $driver)) {
  Start-Process -FilePath $node -ArgumentList ('"{0}"' -f $driver), '--guard' -WindowStyle Hidden
  Log 'guard started (log: bionic-guard.log)'
} else {
  Log 'guard not started: node or bionic-driver.mjs missing'
}

# Window watcher (v6): minimize -> hide (off the taskbar); X -> window stays gone until the icon
# is clicked (bionic-show.exe rebuilds it). Polling only, no hooks. Single-instance mutex.
$watch = Join-Path $root 'bionic-watch.exe'
if (Test-Path $watch) {
  Start-Process -FilePath $watch
  Log 'window watcher started (log: bionic-watch.log)'
} else {
  Log 'window watcher not started: bionic-watch.exe missing'
}

# Renderer warmer: Bionic boots with a hidden window and never paints its first frame, so the first
# open is slow. This forces the first paint via CDP (port 9223) while hidden and keeps it warm,
# so every open is instant. Single-instance; safe to start again.
$warm = Join-Path $root 'bionic-warm.mjs'
if ($node -and (Test-Path $warm)) {
  $warmErr = Join-Path $env:USERPROFILE '.harness-remote\bionic-warm-stderr.log'
  Start-Process -FilePath $node -ArgumentList ('"{0}"' -f $warm) -WindowStyle Hidden -RedirectStandardError $warmErr
  Log 'renderer warmer started (log: bionic-warm.log)'
} else {
  Log 'warmer not started: node or bionic-warm.mjs missing'
}

# Safety guard: hide (not minimize) the main window while Bionic is still booting (first 45 s),
# unless the user has it in the foreground or an open is in progress (show-requested flag fresh).
# v4: same flag contract as bionic-watch.cs / bionic-show.cs; reliable hide call (SWP_HIDEWINDOW).
$flagFile = Join-Path $env:USERPROFILE '.harness-remote\show-requested'
function Test-OpenInProgress {
  try {
    if (-not (Test-Path $flagFile)) { return $false }
    $ts = [long]((Get-Content $flagFile -Raw).Trim())
    return (([DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()) - $ts) -lt 15000
  } catch { return $false }
}
$hideCalls = 0
$deadline = (Get-Date).AddSeconds(45)
while ((Get-Date) -lt $deadline) {
  if (Test-OpenInProgress) { Log 'open in progress (flag fresh) -> leaving window alone'; break }
  $procs = @(Get-Process Bionic -ErrorAction SilentlyContinue)
  foreach ($p in $procs) {
    if (-not $p.StartTime -or ((Get-Date) - $p.StartTime).TotalSeconds -gt 45) { continue }
    $h = [HrHide]::FindMain()
    if ($h -eq [IntPtr]::Zero) { break }
    if ([HrHide]::IsWindowVisible($h) -and -not [HrHide]::IsIconic($h)) {
      $fg = [HrHide]::GetForegroundWindow()
      if ($fg -eq $h) { break }   # user is using it; leave it alone
      # SWP_HIDEWINDOW|SWP_NOSIZE|SWP_NOMOVE|SWP_NOZORDER|SWP_NOACTIVATE = 0x80|0x1|0x2|0x4|0x10
      [void][HrHide]::SetWindowPos($h, [IntPtr]::Zero, 0, 0, 0, 0, 0x8F)
      $hideCalls++
      break
    }
  }
  Start-Sleep -Milliseconds 400
}
Log ("done; hide calls: {0}" -f $hideCalls)
exit 0
