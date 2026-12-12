# close-behavior.ps1: what does Bionic do on WM_CLOSE, and how long to recreate?
$code = @'
using System; using System.Text; using System.Runtime.InteropServices;
public class C {
  public delegate bool EnumProc(IntPtr h, IntPtr l);
  [DllImport("user32.dll")] public static extern bool EnumWindows(EnumProc cb, IntPtr l);
  [DllImport("user32.dll")] public static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr h, int c);
  [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] public static extern bool IsWindow(IntPtr h);
  [DllImport("user32.dll")] public static extern bool PostMessage(IntPtr h, uint msg, IntPtr w, IntPtr l);
  [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h, out uint p);
  public static IntPtr Find() {
    IntPtr b = IntPtr.Zero;
    EnumWindows((h, l) => { var sb = new StringBuilder(256); GetWindowText(h, sb, 256);
      if (sb.ToString() == "Bionic") b = h; return true; }, IntPtr.Zero);
    return b;
  }
  public static bool AnyBionicWindow() {
    bool any = false;
    EnumWindows((h, l) => {
      var sb = new StringBuilder(256); GetWindowText(h, sb, 256);
      if (sb.ToString() == "Bionic") any = true;
      return true;
    }, IntPtr.Zero);
    return any;
  }
}
'@
Add-Type -TypeDefinition $code

function BionicState {
  $found = [C]::AnyBionicWindow()
  $procs = @(Get-Process Bionic -ErrorAction SilentlyContinue)
  $h = [C]::Find()
  $vis = if ($h -ne [IntPtr]::Zero) { [C]::IsWindowVisible($h) } else { 'n/a' }
  Write-Host ('  windowExists=' + $found + ' bionicProcs=' + $procs.Count + ' visible=' + $vis)
}

$h = [C]::Find()
if ($h -eq [IntPtr]::Zero) { Write-Host 'no window to test'; exit 1 }
# make sure it's visible first
[void][C]::ShowWindow($h, 9)
Start-Sleep -Milliseconds 500
Write-Host 'BEFORE close:'; BionicState

Write-Host 'sending WM_CLOSE (simulating X button)...'
[void][C]::PostMessage($h, 0x0010, [IntPtr]::Zero, [IntPtr]::Zero)

foreach ($s in @(1, 3, 5, 8)) {
  Start-Sleep -Milliseconds 1000
  Write-Host ('t+' + $s + 's:'); BionicState
  if ([C]::AnyBionicWindow()) { break }
}

# If gone, measure how long the real exe takes to bring it back
if (-not [C]::AnyBionicWindow()) {
  Write-Host 'window destroyed. timing the real exe to recreate it...'
  $t0 = Get-Date
  $p = Start-Process -FilePath 'C:\Users\Kyle\Documents\Claude Projects\Remote Access App\bionic-show.exe' -PassThru -Wait
  $ms = [int]((Get-Date) - $t0).TotalMilliseconds
  Write-Host ('  exe exit=' + $p.ExitCode + ' wall=' + $ms + 'ms')
  Start-Sleep -Seconds 2
  BionicState
} else {
  Write-Host 'window survived close (just hidden/minimized) -> good, open should be instant'
  [void][C]::ShowWindow([C]::Find(), 9)
}
Write-Host 'done'
