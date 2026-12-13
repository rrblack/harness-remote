// hide-test.cs: create a throwaway top-level window, minimize it, then compare
// ShowWindow(SW_HIDE) vs SetWindowPos(SWP_HIDEWINDOW) for actually hiding it.
using System;
using System.Diagnostics;
using System.Drawing;
using System.Runtime.InteropServices;
using System.Threading;
using System.Windows.Forms;

class HideTest
{
  [DllImport("user32.dll")] static extern bool ShowWindow(IntPtr h, int c);
  [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] static extern bool IsIconic(IntPtr h);
  [DllImport("user32.dll")] static extern bool SetWindowPos(IntPtr h, IntPtr after, int x, int y, int cx, int cy, uint flags);

  const int SW_HIDE = 0, SW_RESTORE = 9;
  const uint SWP_NOMOVE = 0x0002, SWP_NOSIZE = 0x0001, SWP_NOZORDER = 0x0004, SWP_NOACTIVATE = 0x0010, SWP_HIDEWINDOW = 0x0080;

  static void Report(string label, Form f)
  {
    Console.WriteLine(label + "  visible=" + IsWindowVisible(f.Handle) + " iconic=" + IsIconic(f.Handle));
  }

  static void Main()
  {
    var f = new Form { Text = "HideTestWindow", Size = new Size(300, 150), ShowInTaskbar = true };
    f.Show();
    Application.DoEvents();
    Report("1. shown:            ", f);

    f.WindowState = FormWindowState.Minimized;
    Application.DoEvents();
    Report("2. minimized:        ", f);

    ShowWindow(f.Handle, SW_HIDE);
    Application.DoEvents();
    Report("3. after SW_HIDE:    ", f);   // expected to FAIL (still visible/iconic) on minimized window

    ShowWindow(f.Handle, SW_RESTORE);
    Application.DoEvents();
    SetWindowPos(f.Handle, IntPtr.Zero, 0, 0, 0, 0, SWP_NOSIZE | SWP_NOMOVE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_HIDEWINDOW);
    Application.DoEvents();
    Report("4. after SWP_HIDE:   ", f);   // expected to SUCCEED (visible=false)

    Console.WriteLine("DONE - close the test window if any remains");
    f.Close();
  }
}
