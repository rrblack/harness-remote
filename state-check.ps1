# state-check.ps1: full picture of shortcuts + bionic state
$ws = New-Object -ComObject WScript.Shell
$shortcuts = @(
  'C:\Users\Kyle\AppData\Roaming\Microsoft\Internet Explorer\Quick Launch\User Pinned\TaskBar\Bionic.lnk',
  'C:\Users\Kyle\AppData\Roaming\Microsoft\Windows\Start Menu\Programs\Bionic.lnk',
  'C:\Users\Kyle\Desktop\Bionic.lnk'
)
foreach ($p in $shortcuts) {
  if (Test-Path $p) {
    $l = $ws.CreateShortcut($p)
    Write-Host 'SHORTCUT: ' + $p
    Write-Host ('   target      : ' + $l.TargetPath)
    Write-Host ('   args        : ' + $l.Arguments)
    Write-Host ('   iconLoc     : ' + $l.IconLocation)
    $t = $l.TargetPath
    Write-Host ('   targetExist : ' + (Test-Path $t))
  }
}
Write-Host '--- exe file ---'
$exe = 'C:\Users\Kyle\Documents\Claude Projects\Remote Access App\bionic-show.exe'
if (Test-Path $exe) { $f = Get-Item $exe; Write-Host ('   exists, size=' + $f.Length + ', mtime=' + $f.LastWriteTime) } else { Write-Host '   MISSING' }
Write-Host '--- bionic process ---'
$bp = Get-Process Bionic -ErrorAction SilentlyContinue
if ($bp) { foreach ($p in $bp) { Write-Host ('   pid=' + $p.Id + ' started=' + $p.StartTime + ' mem=' + [int]($p.WorkingSet64/1MB) + 'MB') } } else { Write-Host '   NOT RUNNING' }
Write-Host '--- bionic window ---'
$code = @'
using System; using System.Text; using System.Runtime.InteropServices;
public class S {
  public delegate bool EnumProc(IntPtr h, IntPtr l);
  [DllImport("user32.dll")] public static extern bool EnumWindows(EnumProc cb, IntPtr l);
  [DllImport("user32.dll")] public static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] public static extern bool IsIconic(IntPtr h);
  [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h, out uint p);
  public static void Dump() {
    EnumWindows((h, l) => {
      var sb = new StringBuilder(256); GetWindowText(h, sb, 256); string t = sb.ToString();
      if (t.Length > 0 && t.IndexOf("Bionic") >= 0) {
        uint pid; GetWindowThreadProcessId(h, out pid);
        Console.WriteLine("   win: '" + t + "' pid=" + pid + " visible=" + IsWindowVisible(h) + " iconic=" + IsIconic(h));
      }
      return true;
    }, IntPtr.Zero);
  }
}
'@
Add-Type -TypeDefinition $code
[S]::Dump()
Write-Host '--- exe click log (tail) ---'
$log = 'C:\Users\Kyle\.harness-remote\bionic-show.log'
if (Test-Path $log) { Get-Content $log -Tail 40 } else { Write-Host '   no log' }
