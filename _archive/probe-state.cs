// probe-state.cs: print current Bionic window state (read-only).
using System;
using System.Runtime.InteropServices;
using System.Text;

class ProbeState
{
  delegate bool EnumProc(IntPtr h, IntPtr l);
  [StructLayout(LayoutKind.Sequential)] struct POINT { public int x; public int y; }
  [StructLayout(LayoutKind.Sequential)] struct RECT { public int left, top, right, bottom; }
  [StructLayout(LayoutKind.Sequential)] struct WINDOWPLACEMENT {
    public int length;
    public int flags;
    public int showCmd;
    public int ptMinimized;
    public int ptMaximized;
    public POINT ptNormalPosition;
    public RECT rcNormalSize;
  }
  [StructLayout(LayoutKind.Sequential)] struct MINMAXINFO {
    public POINT ptReserved;
    public POINT ptMaxSize;
    public POINT ptMaxPosition;
    public POINT ptMinTrackSize;
    public POINT ptMaxTrackSize;
  }
  [DllImport("user32.dll")] static extern bool EnumWindows(EnumProc cb, IntPtr l);
  [DllImport("user32.dll")] static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] static extern bool IsIconic(IntPtr h);
  [DllImport("user32.dll")] static extern bool IsZoomed(IntPtr h);
  [DllImport("user32.dll")] static extern bool GetWindowPlacement(IntPtr h, out WINDOWPLACEMENT p);
  [DllImport("user32.dll")] static extern bool GetWindowRect(IntPtr h, out RECT r);

  static IntPtr Find()
  {
    IntPtr r = IntPtr.Zero;
    EnumWindows((h, l) =>
    {
      var sb = new StringBuilder(256);
      GetWindowText(h, sb, 256);
      if (sb.ToString() == "Bionic") r = h;
      return true;
    }, IntPtr.Zero);
    return r;
  }

  static void Main()
  {
    var h = Find();
    if (h == IntPtr.Zero) { Console.WriteLine("no Bionic window"); return; }
    Console.WriteLine("hwnd=0x" + h.ToInt64().ToString("X") + " visible=" + IsWindowVisible(h) + " iconic=" + IsIconic(h) + " zoomed=" + IsZoomed(h));
    WINDOWPLACEMENT p;
    if (GetWindowPlacement(h, out p))
    {
      Console.WriteLine("placement: length=" + p.length + " showCmd=" + p.showCmd
        + " minimized=" + p.ptMinimized + " maximized=" + p.ptMaximized
        + " normalPos=(" + p.ptNormalPosition.x + "," + p.ptNormalPosition.y + ")"
        + " normalSize=" + (p.rcNormalSize.right - p.rcNormalSize.left) + "x" + (p.rcNormalSize.bottom - p.rcNormalSize.top));
    }
    RECT r;
    if (GetWindowRect(h, out r))
    {
      Console.WriteLine("windowRect: (" + r.left + "," + r.top + ") " + (r.right - r.left) + "x" + (r.bottom - r.top));
    }
  }
}
