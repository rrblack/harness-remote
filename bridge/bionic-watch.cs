// bionic-watch.cs: background window manager for Bionic.
//
// SAFE by design: plain polling + standard cross-process Win32 window calls.
// NO hooks, NO code injection into Bionic.
//
// What it does (runs hidden at boot, single-instance mutex):
//   1. Close-stays-closed: X still works normally (it destroys the window). When the
//      rebuilt window reappears, it is immediately hidden (SW_HIDE) so it leaves the
//      taskbar and does NOT pop open in full. Exception: if the launcher has a fresh
//      "show requested" sentinel (you clicked the icon), the window is left for it.
//   2. Minimize-to-hide: the instant the window is minimized, it is SW_HIDE'd so it
//      leaves the taskbar entirely. Icon click then re-shows it in ~150 ms.
//   3. Rebuild nudge: if Bionic is running but has NO window, nudge the single
//      instance so the window recreates (it will then be hidden per rule 1).
//
// Coordination file: %USERPROFILE%\.harness-remote\show-requested (written by bionic-show.exe).
//
// Logs to %USERPROFILE%\.harness-remote\bionic-watch.log (self-trimming).
// Build:
//   "C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe" /nologo /target:winexe /out:bionic-watch.exe bionic-watch.cs
using System;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;

class BionicWatch
{
  delegate bool EnumProc(IntPtr h, IntPtr l);

  [DllImport("user32.dll")] static extern bool EnumWindows(EnumProc cb, IntPtr l);
  [DllImport("user32.dll")] static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] static extern bool ShowWindow(IntPtr h, int c);
  [DllImport("user32.dll")] static extern bool IsIconic(IntPtr h);
  [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] static extern bool SetWindowPos(IntPtr h, IntPtr after, int x, int y, int cx, int cy, uint flags);

  const int SW_HIDE = 0;
  const int SW_RESTORE = 9;
  const uint SWP_NOSIZE = 0x0001, SWP_NOMOVE = 0x0002, SWP_NOZORDER = 0x0004, SWP_NOACTIVATE = 0x0010, SWP_HIDEWINDOW = 0x0080;

  static readonly string ExePath = @"C:\Users\Kyle\AppData\Local\Programs\Bionic\Bionic.exe";
  static readonly string FlagPath = Path.Combine(
    Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), @".harness-remote\show-requested");
  const long FLAG_FRESH_MS = 120000;
  static readonly string LogPath = Path.Combine(
    Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), @".harness-remote\bionic-watch.log");
  static readonly DateTime T0 = DateTime.Now;

  static void Log(string msg)
  {
    try
    {
      var dir = Path.GetDirectoryName(LogPath);
      if (dir != null && !Directory.Exists(dir)) Directory.CreateDirectory(dir);
      var fi = new FileInfo(LogPath);
      if (fi.Exists && fi.Length > 1024 * 1024)
      {
        var bytes = File.ReadAllBytes(LogPath);
        int keep = 256 * 1024;
        var tail = new byte[keep];
        Array.Copy(bytes, bytes.Length - keep, tail, 0, keep);
        File.WriteAllBytes(LogPath, tail);
      }
      File.AppendAllText(LogPath,
        DateTime.Now.ToString("HH:mm:ss.fff") + " [" + (int)((DateTime.Now - T0).TotalSeconds) + "s] " + msg + Environment.NewLine);
    }
    catch { }
  }

  static IntPtr FindMain()
  {
    IntPtr found = IntPtr.Zero;
    EnumWindows((h, l) =>
    {
      var sb = new StringBuilder(256);
      GetWindowText(h, sb, 256);
      if (sb.ToString() == "Bionic") found = h;
      return true;
    }, IntPtr.Zero);
    return found;
  }

  static bool BionicRunning(out DateTime oldestStart)
  {
    oldestStart = DateTime.MaxValue;
    var ps = Process.GetProcessesByName("Bionic");
    bool any = false;
    foreach (var p in ps)
    {
      any = true;
      try { if (p.StartTime < oldestStart) oldestStart = p.StartTime; } catch { }
      p.Dispose();
    }
    return any;
  }

  // Reliable hide. SW_HIDE alone leaves minimized Chromium windows stuck in a
  // "hidden but iconic" state (proven in hide-test) that reappears in the taskbar;
  // SetWindowPos SWP_HIDEWINDOW (with a restore first when stuck) fully cleans it.
  static void HideWindow(IntPtr h)
  {
    SetWindowPos(h, IntPtr.Zero, 0, 0, 0, 0, SWP_NOSIZE | SWP_NOMOVE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_HIDEWINDOW);
    if (IsIconic(h))
    {
      ShowWindow(h, SW_RESTORE);
      SetWindowPos(h, IntPtr.Zero, 0, 0, 0, 0, SWP_NOSIZE | SWP_NOMOVE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_HIDEWINDOW);
    }
  }

  // True when bionic-show.exe is (or was just) waiting to open the window.
  static bool ShowRequested()
  {
    try
    {
      var fi = new FileInfo(FlagPath);
      if (!fi.Exists) return false;
      long ts;
      if (!long.TryParse(File.ReadAllText(FlagPath).Trim(), out ts)) return false;
      return (DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() - ts) < FLAG_FRESH_MS;
    }
    catch { return false; }
  }

  static int Main()
  {
    bool newMutex;
    using (var mx = new Mutex(true, "harness-bionic-watch-single-instance", out newMutex))
    {
      if (!newMutex) { Log("another watcher is already running; exiting"); return 0; }

      // Snapshot the window that ALREADY exists at startup and never treat it as "new"
      // (so a watcher restart can never hide the user's active window).
      IntPtr lastHwnd;
      try { lastHwnd = FindMain(); } catch { lastHwnd = IntPtr.Zero; }
      Log("watcher v3 started (pid=" + Process.GetCurrentProcess().Id + ") existing window=" + (lastHwnd == IntPtr.Zero ? "none" : lastHwnd.ToInt64().ToString("X")));

      DateTime lastMinLog = DateTime.MinValue;
      DateTime lastFlagSeen = DateTime.MinValue;
      const double OPEN_GRACE_S = 10;
      while (true)
      {
        try
        {
          DateTime oldest;
          if (BionicRunning(out oldest))
          {
            IntPtr h = FindMain();

            // Open lock: while the launcher's flag is fresh (or was seen within the
            // grace window after an open finished), never hide. This kills the race
            // where the launcher clears the flag a beat before this watcher sees
            // the just-opened window.
            bool flagFresh = ShowRequested();
            if (flagFresh) lastFlagSeen = DateTime.Now;
            bool openLocked = flagFresh || (lastFlagSeen != DateTime.MinValue && (DateTime.Now - lastFlagSeen).TotalSeconds < OPEN_GRACE_S);

            if (h == IntPtr.Zero)
            {
              // Window was destroyed (X close). Deliberately DO NOT nudge a rebuild here:
              // a rebuild pops the window back visible for a moment (the "reopens then
              // closes" flash). Instead leave Bionic windowless (it runs fine in the
              // background) and let the LAUNCHER rebuild it on icon click, where the wait
              // is expected (Opening Bionic... popup).
              lastHwnd = IntPtr.Zero;
            }
            else
            {
              if (h != lastHwnd)
              {
                lastHwnd = h;
                if (IsWindowVisible(h) && !openLocked)
                {
                  HideWindow(h);
                  Log("new window " + h.ToInt64().ToString("X") + " appeared without an open request -> kept hidden");
                }
              }
              if (IsIconic(h) && !openLocked)
              {
                HideWindow(h);
                if ((DateTime.Now - lastMinLog).TotalSeconds > 1)
                {
                  lastMinLog = DateTime.Now;
                  Log("window minimized -> hidden (left taskbar)");
                }
              }
            }
          }
          else
          {
            lastHwnd = IntPtr.Zero;
          }
        }
        catch (Exception ex) { Log("loop error: " + ex.Message); }
        Thread.Sleep(300);
      }
    }
  }
}
