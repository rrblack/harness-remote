// flash-probe.cs: logs Bionic window state transitions every 15 ms for N ms.
// Used to detect any visible flash during minimize->hide or show.
// Build: csc.exe /nologo /out:flash-probe.exe flash-probe.cs
using System;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;

class FP
{
  delegate bool E(IntPtr h, IntPtr l);
  [DllImport("user32.dll")] static extern bool EnumWindows(E cb, IntPtr l);
  [DllImport("user32.dll")] static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] static extern bool IsIconic(IntPtr h);

  static IntPtr Find()
  {
    IntPtr f = IntPtr.Zero;
    EnumWindows((h, l) =>
    {
      var sb = new StringBuilder(256);
      GetWindowText(h, sb, 256);
      if (sb.ToString() == "Bionic") f = h;
      return true;
    }, IntPtr.Zero);
    return f;
  }

  static void Main(string[] a)
  {
    int ms = a.Length > 0 ? int.Parse(a[0]) : 3000;
    var sw = Stopwatch.StartNew();
    string prev = "";
    while (sw.ElapsedMilliseconds < ms)
    {
      IntPtr h = Find();
      string s = h == IntPtr.Zero ? "gone" : (IsWindowVisible(h) ? "VIS" : "hid") + (IsIconic(h) ? "+ICO" : "");
      if (s != prev)
      {
        Console.WriteLine(sw.ElapsedMilliseconds + "ms hwnd=" + (h == IntPtr.Zero ? "-" : h.ToInt64().ToString("X")) + " " + s);
        prev = s;
      }
      Thread.Sleep(15);
    }
  }
}
