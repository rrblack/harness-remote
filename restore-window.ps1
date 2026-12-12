# restore-window.ps1: nudge Bionic and patiently poll for the window (up to 120s). Also list tray buttons.
$code = @'
using System; using System.Text; using System.Runtime.InteropServices;
public class R {
  public delegate bool EnumProc(IntPtr h, IntPtr l);
  [DllImport("user32.dll")] public static extern bool EnumWindows(EnumProc cb, IntPtr l);
  [DllImport("user32.dll")] public static extern bool EnumChildWindows(IntPtr p, EnumProc cb, IntPtr l);
  [DllImport("user32.dll")] public static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] public static extern int GetClassName(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
  public static IntPtr Find() {
    IntPtr b = IntPtr.Zero;
    EnumWindows((h, l) => { var sb = new StringBuilder(256); GetWindowText(h, sb, 256);
      if (sb.ToString() == "Bionic") b = h; return true; }, IntPtr.Zero);
    return b;
  }
  public static bool Any() { return Find() != IntPtr.Zero; }
  public static void Tray() {
    EnumWindows((h, l) => {
      var cls = new StringBuilder(256); GetClassName(h, cls, 256); string cn = cls.ToString();
      if (cn == "TrayNotifyWnd" || cn == "NotifyIconOverflowWindow") {
        EnumChildWindows(h, (c, l2) => {
          var c2 = new StringBuilder(256); GetClassName(c, c2, 256);
          Console.WriteLine("  traybtn: " + c2.ToString());
          return true;
        }, IntPtr.Zero);
      }
      return true;
    }, IntPtr.Zero);
  }
}
'@
Add-Type -TypeDefinition $code

Write-Host '--- tray buttons ---'
[R]::Tray()

Write-Host '--- nudging Bionic ---'
Start-Process 'C:\Users\Kyle\AppData\Local\Programs\Bionic\Bionic.exe'
Write-Host 'polling up to 120s...'
$deadline = (Get-Date).AddSeconds(120)
while ((Get-Date) -lt $deadline) {
  if ([R]::Any()) {
    $h = [R]::Find()
    Write-Host ('WINDOW BACK, visible=' + [R]::IsWindowVisible($h))
    exit 0
  }
  Start-Sleep -Seconds 5
  Write-Host ('  ...still none, procs=' + @(Get-Process Bionic -ErrorAction SilentlyContinue).Count)
}
Write-Host 'TIMEOUT: window never reappeared'
exit 1
