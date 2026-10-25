// bionic-watch.cs: background window manager for Bionic.  v4
//
// SAFE by design: plain polling + standard cross-process Win32 window calls.
// NO hooks, NO code injection into Bionic.
//
// v4 CONTRACT (this fixes the launcher-vs-watcher fight that caused
// "minimize doesn't work / pops right back up / reopens then closes"):
//   * The watcher is the ONLY process that HIDES Bionic's window.
//   * The launcher (bionic-show.exe) is the ONLY process that SHOWS it.
//   * They coordinate through ONE flag file:
//       %USERPROFILE%\.harness-remote\show-requested   (unix-ms timestamp)
//     The launcher writes it while an open is in progress (refreshed every
//     second) and DELETES it on exit. While the flag is fresh (< 15 s) the
//     watcher never touches the window, so the two can no longer stomp on
//     each other.
//   * Minimize -> hidden: the instant the window is minimized and no open is
//     in progress, it is hidden with the PROVEN order (restore first, then
//     SWP_HIDEWINDOW - see hide-test) so it leaves the taskbar entirely.
//     Icon click re-shows it in ~150 ms.
//   * X -> stays gone: the watcher NEVER nudges or re-creates the window.
//     X destroys the window (Bionic keeps running windowless in the
//     background); the next icon click rebuilds it (the launcher shows the
//     "Opening Bionic" popup during that wait). No flash, no pop, ever.
//   * No blind re-showing, no 10 s grace windows: if the user minimized,
//     the hide sticks immediately.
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

  const int SW_RESTORE = 9;
  const uint SWP_NOSIZE = 0x0001, SWP_NOMOVE = 0x0002, SWP_NOZORDER = 0x0004, SWP_NOACTIVATE = 0x0010, SWP_HIDEWINDOW = 0x0080;

  static readonly string FlagPath = Path.Combine(
    Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), @".harness-remote\show-requested");
  // Fresh = an open is in progress (the launcher keeps it fresh every second
  // while active and deletes it on exit). 15 s covers a launcher that died.
  const long FLAG_FRESH_MS = 15000;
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

  // True while bionic-show.exe is (or was just) working on an open.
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

  // Reliable hide, PROVEN order (hide-test): when the window is minimized,
  // RESTORE it first, then SWP_HIDEWINDOW. The old order (hide first, then
  // restore) left Chromium windows stuck in "hidden but iconic" and made
  // this watcher hammer them every 300 ms (see the 12:31 log spam).
  // Verifies the result and retries; returns true when it ended not visible.
  static bool HideWindow(IntPtr h)
  {
    for (int attempt = 0; attempt < 3; attempt++)
    {
      if (IsIconic(h))
      {
        ShowWindow(h, SW_RESTORE);
        Thread.Sleep(80);
      }
      SetWindowPos(h, IntPtr.Zero, 0, 0, 0, 0, SWP_NOSIZE | SWP_NOMOVE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_HIDEWINDOW);
      Thread.Sleep(60);
      if (!IsWindowVisible(h)) return true;
    }
    return !IsWindowVisible(h);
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
      Log("watcher v4 started (pid=" + Process.GetCurrentProcess().Id + ") existing window=" + (lastHwnd == IntPtr.Zero ? "none" : lastHwnd.ToInt64().ToString("X")));

      DateTime lastHideAttempt = DateTime.MinValue;
      DateTime hideBackoffUntil = DateTime.MinValue;
      int consecutiveFails = 0;

      while (true)
      {
        try
        {
          IntPtr h = FindMain();
          if (h != IntPtr.Zero)
          {
            bool openInProgress = ShowRequested();

            if (h != lastHwnd)
            {
              // A (re)built window appeared.
              lastHwnd = h;
              if (openInProgress)
              {
                Log("new window " + h.ToInt64().ToString("X") + " appeared, open in progress (flag fresh) -> launcher owns it, staying hands-off");
              }
              else if (IsWindowVisible(h))
              {
                // Boot case (or any window that appeared without an open request):
                // keep it out of the taskbar instead of popping it open in full.
                bool ok = HideWindow(h);
                Log("new window " + h.ToInt64().ToString("X") + " appeared without an open request -> " + (ok ? "hidden" : "HIDE FAILED"));
              }
            }
            else if (IsIconic(h) && !openInProgress)
            {
              // User minimized it -> hide it so it leaves the taskbar.
              // Cooldown + backoff so a stuck state can never be hammered.
              if (DateTime.Now >= hideBackoffUntil &&
                  (DateTime.Now - lastHideAttempt).TotalMilliseconds >= 2000)
              {
                lastHideAttempt = DateTime.Now;
                bool ok = HideWindow(h);
                if (ok)
                {
                  consecutiveFails = 0;
                  Log("window minimized -> hidden (left taskbar)");
                }
                else
                {
                  consecutiveFails++;
                  if (consecutiveFails >= 3)
                  {
                    hideBackoffUntil = DateTime.Now.AddSeconds(15);
                    consecutiveFails = 0;
                    Log("hide failed 3x in a row -> backing off 15s (window stuck)");
                  }
                  else
                  {
                    Log("hide attempt failed (window still visible), retrying in 2s");
                  }
                }
              }
            }
            // visible + non-iconic: user is using it (or it was just opened).
            // The watcher never touches a visible window. Done.
          }
          else
          {
            // Window destroyed (X) or Bionic not running.
            // v4: do NOTHING. No nudge, ever. The window stays gone and Bionic
            // keeps running windowless; the launcher rebuilds it on icon click.
            if (lastHwnd != IntPtr.Zero)
            {
              Log("main window gone (X or app restart) -> staying hands-off until an open is requested");
              lastHwnd = IntPtr.Zero;
            }
          }
        }
        catch (Exception ex) { Log("loop error: " + ex.Message); }
        Thread.Sleep(300);
      }
    }
  }
}
