// bionic-restore-close.cs: one-shot tool. Re-adds the Close item to Bionic's window
// system menu so the X button works again (undoes the earlier SC_CLOSE removal on
// the CURRENT window only; any future window has X working by default).
using System;
using System.Runtime.InteropServices;
using System.Text;

class RestoreClose
{
  delegate bool EnumProc(IntPtr h, IntPtr l);
  [DllImport("user32.dll")] static extern bool EnumWindows(EnumProc cb, IntPtr l);
  [DllImport("user32.dll")] static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] static extern IntPtr GetSystemMenu(IntPtr h, bool rebuild);
  [DllImport("user32.dll")] static extern int AppendMenu(IntPtr m, uint flags, IntPtr id, string text);
  [DllImport("user32.dll")] static extern bool RemoveMenu(IntPtr m, uint pos, uint flags);

  const uint SC_CLOSE = 0xF020;
  const uint MF_BYCOMMAND = 0;
  const uint MF_STRING = 0x0;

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

  static int Main()
  {
    var h = Find();
    if (h == IntPtr.Zero) { Console.WriteLine("no Bionic window found"); return 1; }
    var menu = GetSystemMenu(h, false);
    if (menu == IntPtr.Zero) { Console.WriteLine("no system menu"); return 1; }
    int before = AppendMenu(menu, MF_STRING, (IntPtr)SC_CLOSE, "Close");
    Console.WriteLine("AppendMenu(SC_CLOSE) previous count=" + before + (before == -1 ? " (FAILED)" : " (OK, X restored)"));
    return before == -1 ? 1 : 0;
  }
}
