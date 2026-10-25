// bionic-show.cs: fast "show (or start, then show) Bionic" helper for the desktop/taskbar icon.
// Native winexe so an icon click is instant: no PowerShell, no console box.
//
// SAFE by design: only standard user32 window calls (FindWindow/ShowWindow/SetForegroundWindow).
// NO window hooks of any kind.
//
// Behavior:
//   1. Bionic window exists (visible, hidden, or minimized) -> restore + foreground (~150 ms).
//   2. Bionic running but its window was destroyed -> nudge the single-instance and wait
//      patiently (up to 120 s) with a small "Opening Bionic..." popup; the window is shown
//      the moment it reappears.
//   3. Bionic not running at all -> start it hidden (with the harness debug port) and wait as in (2).
//
// Logs every step to %USERPROFILE%\.harness-remote\bionic-show.log
// Build:
//   "C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe" /nologo /target:winexe ^
//     /reference:System.Windows.Forms.dll /reference:System.Drawing.dll ^
//     /out:bionic-show.exe bionic-show.cs
using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Windows.Forms;

class BionicShow
{
  delegate bool EnumProc(IntPtr h, IntPtr l);

  [DllImport("user32.dll")] static extern bool EnumWindows(EnumProc cb, IntPtr l);
  [DllImport("user32.dll")] static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] static extern bool ShowWindow(IntPtr h, int c);
  [DllImport("user32.dll")] static extern bool SetForegroundWindow(IntPtr h);
  [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] static extern bool IsIconic(IntPtr h);
  [DllImport("user32.dll")] static extern bool SetWindowPos(IntPtr h, IntPtr after, int x, int y, int cx, int cy, uint flags);

  const uint SWP_NOSIZE = 0x0001, SWP_NOMOVE = 0x0002, SWP_NOZORDER = 0x0004, SWP_SHOWWINDOW = 0x0040;
  const int HOLD_MS = 5000;
  [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();
  [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
  [DllImport("kernel32.dll")] static extern uint GetCurrentThreadId();
  [DllImport("user32.dll")] static extern bool AttachThreadInput(uint a, uint b, bool attach);
  [DllImport("user32.dll")] static extern void keybd_event(byte b, byte s, uint f, IntPtr e);

  const byte VK_MENU = 0x12;
  const uint KEYEVENTF_KEYUP = 0x0002;
  const int WAIT_TIMEOUT_MS = 120000;

  static readonly string ExePath  = @"C:\Users\Kyle\AppData\Local\Programs\Bionic\Bionic.exe";
  static readonly string AppDir   = @"C:\Users\Kyle\Documents\Claude Projects\Remote Access App";
  static readonly string Launcher = AppDir + @"\launch-bionic-hidden.vbs";
  static readonly string LogPath  = Path.Combine(
    Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), @".harness-remote\bionic-show.log");
  static readonly string FlagPath = Path.Combine(
    Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), @".harness-remote\show-requested");

  // Tells bionic-watch.exe: an open is in progress, do not hide the window.
  static void WriteShowFlag()
  {
    try
    {
      File.WriteAllText(FlagPath, DateTimeOffset.UtcNow.ToUnixTimeMilliseconds().ToString());
    }
    catch { }
  }

  static void ClearShowFlag()
  {
    try { if (File.Exists(FlagPath)) File.Delete(FlagPath); } catch { }
  }

  static readonly Stopwatch T0 = Stopwatch.StartNew();

  static void Log(string msg)
  {
    try
    {
      var dir = Path.GetDirectoryName(LogPath);
      if (dir != null && !Directory.Exists(dir)) Directory.CreateDirectory(dir);
      File.AppendAllText(LogPath,
        DateTime.Now.ToString("HH:mm:ss.fff") + " [" + T0.ElapsedMilliseconds + "ms] " + msg + Environment.NewLine);
    }
    catch { }
  }

  static void TrimLog()
  {
    try
    {
      var fi = new FileInfo(LogPath);
      if (fi.Exists && fi.Length > 1024 * 1024)
      {
        var bytes = File.ReadAllBytes(LogPath);
        int keep = 256 * 1024;
        var tail = new byte[keep];
        Array.Copy(bytes, bytes.Length - keep, tail, 0, keep);
        File.WriteAllBytes(LogPath, tail);
      }
    }
    catch { }
  }

  // ALT tap grants this process the right to set the foreground window.
  static void GrabForegroundRights()
  {
    keybd_event(VK_MENU, 0, 0, IntPtr.Zero);
    keybd_event(VK_MENU, 0, KEYEVENTF_KEYUP, IntPtr.Zero);
  }

  // Returns the main Bionic window: prefers visible non-minimized, else hidden/minimized.
  static IntPtr FindMain()
  {
    IntPtr visible = IntPtr.Zero, any = IntPtr.Zero;
    EnumWindows((h, l) =>
    {
      var sb = new StringBuilder(256);
      GetWindowText(h, sb, 256);
      if (sb.ToString() == "Bionic")
      {
        if (IsWindowVisible(h) && !IsIconic(h)) visible = h;
        else if (any == IntPtr.Zero) any = h;
      }
      return true;
    }, IntPtr.Zero);
    return visible != IntPtr.Zero ? visible : any;
  }

  static bool Show(IntPtr h)
  {
    bool vis = IsWindowVisible(h), iconic = IsIconic(h);
    // SWP_SHOWWINDOW is the reliable show (works even from a stuck hidden+iconic state).
    SetWindowPos(h, IntPtr.Zero, 0, 0, 0, 0, SWP_NOSIZE | SWP_NOMOVE | SWP_NOZORDER | SWP_SHOWWINDOW);
    if (IsIconic(h)) ShowWindow(h, 9); // SW_RESTORE if still minimized
    Log("Show: h=" + h.ToInt64().ToString("X") + " before(vis=" + vis + ",iconic=" + iconic + ") SWP_SHOWWINDOW done");
    Thread.Sleep(120);
    bool fg = SetForegroundWindow(h);
    if (!fg)
    {
      GrabForegroundRights();
      fg = SetForegroundWindow(h);
      if (!fg)
      {
        IntPtr cur = GetForegroundWindow();
        if (cur != IntPtr.Zero && cur != h)
        {
          uint fgPid; uint fgThread = GetWindowThreadProcessId(cur, out fgPid);
          uint c = GetCurrentThreadId();
          AttachThreadInput(c, fgThread, true);
          fg = SetForegroundWindow(h);
          AttachThreadInput(c, fgThread, false);
        }
      }
    }
    Log("after: vis=" + IsWindowVisible(h) + " fgIsBionic=" + (GetForegroundWindow() == h) + " took=" + T0.ElapsedMilliseconds + "ms");
    return true;
  }

  // Show, then hold: Bionic sometimes minimizes a window late (async single-instance
  // logic). Re-assert on every pass, and keep the open-lock flag fresh for the watcher.
  static void ShowAndHold(IntPtr h)
  {
    Show(h);
    var sw = Stopwatch.StartNew();
    while (sw.ElapsedMilliseconds < HOLD_MS)
    {
      Thread.Sleep(1000);
      WriteShowFlag();
      if (IsIconic(h) || !IsWindowVisible(h))
      {
        Log("hold: window got minimized/hidden again -> re-shown");
        Show(h);
      }
    }
  }

  // Waits for the window with a small floating "Opening Bionic..." popup (no taskbar entry).
  static IntPtr WaitWithPopup(int timeoutMs, int tickMs, bool keepFlagFresh)
  {
    var f = new Form();
    f.FormBorderStyle = FormBorderStyle.None;
    f.StartPosition = FormStartPosition.CenterScreen;
    f.ShowInTaskbar = false;
    f.TopMost = true;
    f.Size = new Size(320, 64);
    f.BackColor = Color.FromArgb(24, 26, 32);
    var lbl = new Label();
    lbl.Dock = DockStyle.Fill;
    lbl.ForeColor = Color.White;
    lbl.Font = new Font("Segoe UI", 11.5f);
    lbl.TextAlign = ContentAlignment.MiddleCenter;
    lbl.Text = "Opening Bionic\u2026";
    f.Controls.Add(lbl);

    IntPtr found = IntPtr.Zero;
    try
    {
      f.Show();
      var sw = Stopwatch.StartNew();
      int secsShown = -1;
      while (sw.ElapsedMilliseconds < timeoutMs)
      {
        found = FindMain();
        if (found != IntPtr.Zero)
        {
          Log("WaitWithPopup: window appeared after " + (int)sw.ElapsedMilliseconds + "ms");
          break;
        }
        int s = (int)(sw.ElapsedMilliseconds / 1000);
        if (s != secsShown)
        {
          secsShown = s;
          lbl.Text = "Opening Bionic\u2026  (" + s + "s)";
          if (keepFlagFresh && s % 5 == 0) WriteShowFlag();
        }
        Application.DoEvents();
        Thread.Sleep(tickMs);
      }
    }
    finally
    {
      f.Dispose();
    }
    return found;
  }

  static int Main()
  {
    TrimLog();
    Log("=== start (pid=" + Process.GetCurrentProcess().Id + ") ===");
    bool running = false;
    try { running = Process.GetProcessesByName("Bionic").Length > 0; } catch { }
    Log("Bionic processes: " + (running ? "yes" : "NO"));

    try
    {
      // 1) Fast path: window exists (visible, hidden, or minimized) -> show it.
      IntPtr h = FindMain();
      if (h != IntPtr.Zero)
      {
        WriteShowFlag();
        try
        {
          ShowAndHold(h);
          Log("=== done, exit 0 (fast path, " + T0.ElapsedMilliseconds + "ms) ===");
          return 0;
        }
        finally { ClearShowFlag(); }
      }

      // 2) No window: start Bionic (hidden) if dead, else nudge the single instance.
      if (running)
      {
        try { Process.Start(ExePath); Log("window destroyed -> nudged single-instance"); }
        catch (Exception ex) { Log("nudge failed: " + ex.Message); }
      }
      else
      {
        Process.Start(new ProcessStartInfo
        {
          FileName = Environment.GetEnvironmentVariable("SystemRoot") + @"\System32\wscript.exe",
          Arguments = "\"" + Launcher + "\"",
          UseShellExecute = false,
          WindowStyle = ProcessWindowStyle.Hidden
        });
        Log("Bionic was not running -> started hidden via VBS (port 9222)");
      }

      // 3) Wait patiently for the window; show it the moment it appears.
      //    Flag is set so the watcher does not hide the window while we wait.
      WriteShowFlag();
      try
      {
        IntPtr w = WaitWithPopup(WAIT_TIMEOUT_MS, 300, true);
        if (w != IntPtr.Zero)
        {
          ShowAndHold(w);
          Log("=== done, exit 0 (waited " + T0.ElapsedMilliseconds + "ms) ===");
          return 0;
        }

        Log("=== done, exit 1 (window never appeared in " + WAIT_TIMEOUT_MS / 1000 + "s) ===");
        MessageBox.Show(
          "Bionic is starting, but its window has not appeared yet.\n\nClick OK and try the icon again in a few seconds.",
          "Opening Bionic", MessageBoxButtons.OK, MessageBoxIcon.Information);
        return 1;
      }
      finally
      {
        ClearShowFlag();
      }
    }
    catch (Exception ex)
    {
      Log("EXCEPTION: " + ex);
      return 99;
    }
  }
}
