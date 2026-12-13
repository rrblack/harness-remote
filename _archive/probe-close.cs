// probe-close.cs: READ-ONLY probe of the Bionic window frame (does NOT change anything).
using System;
using System.Runtime.InteropServices;
using System.Text;

class Probe
{
  delegate bool EnumProc(IntPtr h, IntPtr l);
  [DllImport("user32.dll")] static extern bool EnumWindows(EnumProc cb, IntPtr l);
  [DllImport("user32.dll")] static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] static extern int GetWindowLong(IntPtr h, int idx);
  [DllImport("user32.dll")] static extern IntPtr GetSystemMenu(IntPtr h, bool rebuild);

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
    long style = GetWindowLong(h, -16); // GWL_STYLE
    const long WS_SYSMENU = 0x00040000, WS_CAPTION = 0x00C00000, WS_MINIMIZEBOX = 0x00020000, WS_MAXIMIZEBOX = 0x00010000;
    Console.WriteLine("hwnd=0x" + h.ToInt64().ToString("X"));
    Console.WriteLine("GWL_STYLE=0x" + style.ToString("X8"));
    Console.WriteLine("WS_CAPTION=" + ((style & WS_CAPTION) != 0) + " WS_SYSMENU=" + ((style & WS_SYSMENU) != 0)
      + " WS_MINIMIZEBOX=" + ((style & WS_MINIMIZEBOX) != 0) + " WS_MAXIMIZEBOX=" + ((style & WS_MAXIMIZEBOX) != 0));
    var menu = GetSystemMenu(h, false);
    Console.WriteLine("GetSystemMenu=" + (menu == IntPtr.Zero ? "NULL" : "0x" + menu.ToInt64().ToString("X")));
  }
}
