# bionic-show.ps1: show (or start, then show) the Bionic window.
# Used by the desktop Bionic shortcut: one click brings the already-running instance up.
# If Bionic is not running, it is started hidden with the harness debug port, then shown.
$ErrorActionPreference = 'Continue'
$exe = 'C:\Users\Kyle\AppData\Local\Programs\Bionic\Bionic.exe'
$dir = Split-Path -Parent $MyInvocation.MyCommand.Path
$launcher = Join-Path $dir 'launch-bionic-hidden.vbs'
$wscript = Join-Path $env:SystemRoot 'System32\wscript.exe'

$code = @'
using System; using System.Text; using System.Collections; using System.Runtime.InteropServices;
public class HrShow {
  public delegate bool EnumProc(IntPtr h, IntPtr l);
  [DllImport("user32.dll")] public static extern bool EnumWindows(EnumProc cb, IntPtr l);
  [DllImport("user32.dll")] public static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr h, int c);
  [DllImport("user32.dll")] public static extern bool SetForegroundWindow(IntPtr h);
  [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] public static extern bool IsIconic(IntPtr h);
  [DllImport("user32.dll")] public static extern IntPtr GetForegroundWindow();
  public static IntPtr FindMain() {
    IntPtr best = IntPtr.Zero;
    EnumWindows((h, l) => {
      var sb = new StringBuilder(256); GetWindowText(h, sb, 256);
      if (sb.ToString() == "Bionic" && IsWindowVisible(h) && !IsIconic(h)) best = h;
      return true;
    }, IntPtr.Zero);
    if (best != IntPtr.Zero) return best;
    EnumWindows((h, l) => {
      var sb = new StringBuilder(256); GetWindowText(h, sb, 256);
      if (sb.ToString() == "Bionic") best = h;
      return true;
    }, IntPtr.Zero);
    return best;
  }
}
'@
Add-Type -TypeDefinition $code

function Show-Window([IntPtr]$h) {
  [void][HrShow]::ShowWindow($h, 9)          # SW_RESTORE (also unhides)
  Start-Sleep -Milliseconds 350
  [void][HrShow]::SetForegroundWindow($h)
}

$proc = Get-Process Bionic -ErrorAction SilentlyContinue | Select-Object -First 1
if ($proc) {
  $h = [HrShow]::FindMain()
  if ($h -ne [IntPtr]::Zero) {
    Show-Window $h
    exit 0
  }
  # process exists but no window found yet; give it a moment
  Start-Sleep -Seconds 2
  $h = [HrShow]::FindMain()
  if ($h -ne [IntPtr]::Zero) { Show-Window $h; exit 0 }
  # still nothing: nudge with a single-instance handoff, then try again
  Start-Process $exe
  Start-Sleep -Seconds 3
  $h = [HrShow]::FindMain()
  if ($h -ne [IntPtr]::Zero) { Show-Window $h; exit 0 }
  exit 1
} else {
  Start-Process -FilePath $wscript -ArgumentList ('"{0}"' -f $launcher)
  $deadline = (Get-Date).AddSeconds(25)
  while ((Get-Date) -lt $deadline) {
    $h = [HrShow]::FindMain()
    if ($h -ne [IntPtr]::Zero) { Show-Window $h; exit 0 }
    Start-Sleep -Milliseconds 400
  }
  exit 1
}
