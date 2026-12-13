// bionic-watch.cs: background window manager for Bionic.  v7
//
// SAFE by design: plain polling + standard cross-process Win32 window calls.
// NO hooks, NO code injection into Bionic.
//
// v5 CONTRACT (pairs with bionic-show.cs v5, unchanged in v6):
//   * The watcher is the ONLY process that HIDES Bionic's window.
//   * The launcher (bionic-show.exe) is the ONLY process that SHOWS it.
//   * They coordinate through ONE flag file:
//       %USERPROFILE%\.harness-remote\show-requested   (unix-ms timestamp)
//     The launcher writes it while an open is in progress (refreshed every
//     second) and DELETES it on exit. While the flag is fresh (< 15 s) the
//     watcher never touches the window, so the two cannot stomp on each other.
//   * Minimize -> hidden, NO FLASH: the hide is one atomic Win32 call
//     (SetWindowPlacement with showCmd=SW_HIDE, minimized cleared). The old
//     order (SW_RESTORE first) visibly restored the window for a moment
//     before hiding it - that was the flash.
//   * X -> stays gone: the watcher NEVER nudges or re-creates the window.
//     X destroys the window (Bionic keeps running windowless); the next icon
//     click rebuilds it (the launcher shows the "Opening Bionic" popup and a
//     bounded hold covers Bionic's late minimize of rebuilt windows).
//
// v6 FIXES (2026-12-12). bionic-watch.log proved the watcher was HIDING the
// user's ACTIVE window while they worked ("Bionic closes on its own when I
// click off to another chat"): cross-process GetWindowText intermittently
// returns empty while Bionic's UI thread is busy re-rendering a heavy chat,
// so v5's exact title=="Bionic" match went blind for a poll or two, logged
// "main window gone", RESET lastHwnd, and then treated the very same window
// as "new ... without an open request" and hid it. Three layers fix it:
//   1. Known-handle revalidation: when no window reads as "Bionic", FindMain
//      revalidates the remembered handle via IsWindow + owner process +
//      GetClassName("Chrome_WidgetWin_1"). The class name is immutable and
//      readable without the target thread, so a busy-thread title-read
//      failure no longer makes the watcher blind to its own window.
//   2. Gone debounce: GONE_STREAK (10) consecutive missed polls (10 x 100 ms
//      = 1 s) are required before logging "main window gone".
//   3. Never hide a known handle: knownHwnd remembers every handle seen this
//      run and is never cleared. The boot hide rule fires only for a GENUINELY
//      new handle (real boot / X-rebuild). A window that flaps out of view and
//      back with the same handle is the same window: it is left alone.
//
// v7 FIXES (2026-12-13). Two more "closing when clicking chats" events
// (bionic-watch.log 11:41:33 and 11:42:22) exposed two remaining holes:
//   a. FindMain still matched by exact title "Bionic", but the title is
//      dynamic ("LM Studio" during boot, "Bionic - <chat>" with a chat open).
//      The watcher went blind during a cold start, lost the live window, and
//      hid it as "new without an open request" (the 11:42:22 incident).
//   b. The boot-hide branch had no foreground check: a genuinely new window
//      that the user was ALREADY IN got hidden (the 11:41:33 incident, where
//      450912 was the foreground window when it was hidden).
// v7: identify by process + class only, never by title; prefer the tracked
// handle so a transient second Chrome_WidgetWin_1 window can never steal
// tracking; and never hide the foreground window.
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

  [StructLayout(LayoutKind.Sequential)] struct POINT { public int x; public int y; }
  [StructLayout(LayoutKind.Sequential)] struct RECT { public int left, top, right, bottom; }
  // Matches the Win32 layout: ptMinPosition and ptMaxPosition are POINTs.
  // (Earlier versions declared them as single ints, which shifted every field
  // after showCmd; that is why the placement fields "looked like garbage".)
  [StructLayout(LayoutKind.Sequential)] struct WINDOWPLACEMENT {
    public int length;
    public int flags;
    public int showCmd;
    public POINT ptMinPosition;
    public POINT ptMaxPosition;
    public RECT rcNormalPosition;
  }

  [DllImport("user32.dll")] static extern bool EnumWindows(EnumProc cb, IntPtr l);
  [DllImport("user32.dll")] static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] static extern int GetClassName(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] static extern bool IsWindow(IntPtr h);
  [DllImport("user32.dll")] static extern bool ShowWindow(IntPtr h, int c);
  [DllImport("user32.dll")] static extern bool IsIconic(IntPtr h);
  [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] static extern bool IsZoomed(IntPtr h);
  [DllImport("user32.dll")] static extern bool SetWindowPos(IntPtr h, IntPtr after, int x, int y, int cx, int cy, uint flags);
  [DllImport("user32.dll")] static extern bool GetWindowPlacement(IntPtr h, ref WINDOWPLACEMENT p);
  [DllImport("user32.dll")] static extern bool SetWindowPlacement(IntPtr h, ref WINDOWPLACEMENT p);
  [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
  [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();

  // True only for windows owned by Bionic.exe. Matching on the title alone also
  // caught other windows titled "Bionic" (e.g. File Explorer open on the Bionic
  // install folder), which the watcher would then hide on minimize.
  static bool IsBionicProcess(IntPtr h)
  {
    try
    {
      uint pid;
      GetWindowThreadProcessId(h, out pid);
      if (pid == 0) return false;
      using (var p = Process.GetProcessById((int)pid))
        return string.Equals(p.ProcessName, "Bionic", StringComparison.OrdinalIgnoreCase);
    }
    catch { return false; }
  }

  const int SW_HIDE = 0;
  const int SW_RESTORE = 9;
  const int SW_SHOWMAXIMIZED = 3;
  const uint SWP_NOSIZE = 0x0001, SWP_NOMOVE = 0x0002, SWP_NOZORDER = 0x0004, SWP_NOACTIVATE = 0x0010, SWP_HIDEWINDOW = 0x0080;

  // v6: Electron/Chromium top-level windows use this class. Immutable, and
  // GetClassName does not need the target thread to respond, so it is a
  // reliable identity check even while Bionic's UI thread is busy.
  const string ElectronClass = "Chrome_WidgetWin_1";

  static readonly string FlagPath = Path.Combine(
    Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), @".harness-remote\show-requested");
  // Fresh = an open is in progress (the launcher keeps it fresh every second
  // while active and deletes it on exit). 15 s covers a launcher that died.
  const long FLAG_FRESH_MS = 15000;
  // Source of truth for the window's maximized state. IsZoomed() does NOT
  // survive a minimize (it goes false), and Electron's placement fields are
  // garbage, so the state at hide time is recorded here and the launcher
  // reads it when bringing the window back.
  static readonly string MaximizedPath = Path.Combine(
    Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), @".harness-remote\window-maximized");

  // Records the STICKY maximized observation (captured while the window was
  // visible, where IsZoomed is accurate) instead of querying IsZoomed at hide
  // time - proven: a minimize ALONE clears the zoom state, so at hide time
  // IsZoomed is already false and would always record "0".
  static void RecordMaximized(bool maximized)
  {
    try
    {
      var dir = Path.GetDirectoryName(MaximizedPath);
      if (dir != null && !Directory.Exists(dir)) Directory.CreateDirectory(dir);
      File.WriteAllText(MaximizedPath, maximized ? "1" : "0");
    }
    catch { }
  }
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

  // v7: identify by process + class, never by title. Bionic's title is
  // dynamic ("LM Studio" at boot, "Bionic - <chat>" with a chat open), so the
  // old exact-title match went blind, the watcher lost the live window, then
  // hid it as "new without an open request" (the "closing when clicking
  // chats" bug, logs 11:41:33 and 11:42:22 on 2026-12-13). The tracked
  // handle is preferred so a transient popup can never steal tracking;
  // enumeration (visible first, then hidden/iconic) discovers new windows.
  static IntPtr FindMain(IntPtr known)
  {
    if (known != IntPtr.Zero && IsWindow(known) && IsBionicProcess(known))
    {
      var cb = new StringBuilder(256);
      GetClassName(known, cb, 256);
      if (cb.ToString() == ElectronClass) return known;
    }
    IntPtr visible = IntPtr.Zero, any = IntPtr.Zero;
    EnumWindows((h, l) =>
    {
      var cb = new StringBuilder(256);
      GetClassName(h, cb, 256);
      if (cb.ToString() != ElectronClass) return true;
      if (!IsBionicProcess(h)) return true;
      if (IsWindowVisible(h) && !IsIconic(h)) visible = h;
      else if (any == IntPtr.Zero) any = h;
      return true;
    }, IntPtr.Zero);
    if (visible != IntPtr.Zero) return visible;
    return any;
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

  // Reliable hide, v5: ONE atomic call. SetWindowPlacement with
  // showCmd=SW_HIDE and ptMinimized cleared takes a minimized window straight
  // to hidden with no intermediate visible state - no restore flash.
  // (The old restore-first order worked but visibly flashed the window.)
  // Verifies the result, retries, and only as a last resort falls back to the
  // old flashing order so a stuck state can never win.
  static bool HideWindow(IntPtr h)
  {
    for (int attempt = 0; attempt < 3; attempt++)
    {
      bool didAtomic = false;
      WINDOWPLACEMENT p = new WINDOWPLACEMENT();
      p.length = Marshal.SizeOf(typeof(WINDOWPLACEMENT));   // required by Get/SetWindowPlacement
      if (GetWindowPlacement(h, ref p))
      {
        // flags = 0: Windows ignores the min/max positions, so a maximized
        // window stays maximized while hidden and comes back maximized.
        p.flags = 0;
        p.showCmd = SW_HIDE;
        didAtomic = SetWindowPlacement(h, ref p);
      }
      if (!didAtomic)
      {
        SetWindowPos(h, IntPtr.Zero, 0, 0, 0, 0, SWP_NOSIZE | SWP_NOMOVE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_HIDEWINDOW);
      }
      Thread.Sleep(60);
      if (!IsWindowVisible(h)) return true;
    }
    // Last resort: the old (flashing) order. A flash beats a stuck window.
    // Placement-aware: a maximized window must be restored maximized, or its
    // (invalid, -1,-1) normal position leaks into the next open.
    if (IsIconic(h)) { ShowWindow(h, IsZoomed(h) ? SW_SHOWMAXIMIZED : SW_RESTORE); Thread.Sleep(80); }
    SetWindowPos(h, IntPtr.Zero, 0, 0, 0, 0, SWP_NOSIZE | SWP_NOMOVE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_HIDEWINDOW);
    Thread.Sleep(60);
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
      IntPtr lastHwnd = IntPtr.Zero;
      try { lastHwnd = FindMain(IntPtr.Zero); } catch { lastHwnd = IntPtr.Zero; }
      // v6: knownHwnd remembers EVERY handle seen this run and is never
      // cleared (not even by a "gone" period). The boot hide rule may only
      // fire for a genuinely new handle; a flapping window keeps its identity.
      IntPtr knownHwnd = lastHwnd;
      // v6: consecutive polls without the window. Only a sustained absence
      // counts as gone; a busy-thread title-read blip must not reset state.
      int missStreak = 0;
      Log("watcher v7 started (pid=" + Process.GetCurrentProcess().Id + ") existing window=" + (lastHwnd == IntPtr.Zero ? "none" : lastHwnd.ToInt64().ToString("X")));

      DateTime lastHideAttempt = DateTime.MinValue;
      DateTime hideBackoffUntil = DateTime.MinValue;
      int consecutiveFails = 0;

      // Sticky maximized state: updated on every poll where the window is
      // visible (the only time IsZoomed is trustworthy). Survives watcher
      // restarts by seeding from the last recorded value.
      bool stickyMaximized = false;

      // v6: polls missed before the window counts as gone (10 x 100 ms = 1 s).
      const int GONE_STREAK = 10;
      try
      {
        if (File.Exists(MaximizedPath)) stickyMaximized = File.ReadAllText(MaximizedPath).Trim() == "1";
      }
      catch { }

      while (true)
      {
        try
        {
          IntPtr h = FindMain(knownHwnd);
          if (h != IntPtr.Zero)
          {
            missStreak = 0;
            // Refresh the sticky state ONLY while the window is truly open
            // (visible AND not minimized). A minimized window is "visible" to
            // IsWindowVisible, and its IsZoomed is already false, so updating
            // there would corrupt the sticky value. A hidden window (already
            // processed) must not update it either.
            if (IsWindowVisible(h) && !IsIconic(h)) stickyMaximized = IsZoomed(h);

            bool openInProgress = ShowRequested();

            if (h != lastHwnd)
            {
              // A (re)built window appeared.
              bool everKnown = (h == knownHwnd);
              lastHwnd = h;
              knownHwnd = h;
              if (openInProgress)
              {
                Log("new window " + h.ToInt64().ToString("X") + " appeared, open in progress (flag fresh) -> launcher owns it, staying hands-off");
              }
              else if (everKnown)
              {
                // v6: the SAME handle reappeared after a read blip. This is not
                // a new window; the old code hid the user's active window here.
                Log("window " + h.ToInt64().ToString("X") + " reappeared after read blip -> same window, leaving it alone");
              }
              else if (IsWindowVisible(h))
              {
                // v7: never hide the window the user is IN. 450912 was hidden
                // at 11:41:33 while it was the foreground window; hiding what
                // the user is looking at IS the bug.
                if (GetForegroundWindow() == h)
                {
                  Log("new window " + h.ToInt64().ToString("X") + " appeared without an open request but is FOREGROUND -> leaving it alone");
                }
                else
                {
                  // Boot case (or any GENUINELY new window that appeared without
                  // an open request): keep it out of the taskbar instead of
                  // popping it open in full.
                  RecordMaximized(stickyMaximized);
                  bool ok = HideWindow(h);
                  Log("new window " + h.ToInt64().ToString("X") + " appeared without an open request -> " + (ok ? "hidden (atomic, no flash)" : "HIDE FAILED"));
                }
              }
            }
            else if (IsIconic(h) && IsWindowVisible(h) && !openInProgress)
            {
              // User minimized it (visible + minimized = the moment of the
              // minimize click). A hidden+iconic window is ALREADY processed
              // and must be left alone (no re-hide loop). -> hide it so it
              // leaves the taskbar. NO FLASH.
              // Cooldown + backoff so a stuck state can never be hammered.
              if (DateTime.Now >= hideBackoffUntil &&
                  (DateTime.Now - lastHideAttempt).TotalMilliseconds >= 2000)
              {
                lastHideAttempt = DateTime.Now;
                RecordMaximized(stickyMaximized);
                bool ok = HideWindow(h);
                if (ok)
                {
                  consecutiveFails = 0;
                  Log("window minimized -> hidden (atomic, no flash)");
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
            // v5/v6: do NOTHING. No nudge, ever. The window stays gone and Bionic
            // keeps running windowless; the launcher rebuilds it on icon click.
            // v6: debounced. Log once per absence, only after GONE_STREAK
            // consecutive missed polls, and NEVER clear lastHwnd/knownHwnd
            // here: a brief absence (busy UI thread) must not make the window
            // look "new" when it comes back.
            missStreak++;
            if (missStreak == GONE_STREAK && lastHwnd != IntPtr.Zero)
            {
              Log("main window gone (X or app restart) -> staying hands-off until an open is requested");
            }
          }
        }
        catch (Exception ex) { Log("loop error: " + ex.Message); }
        Thread.Sleep(100);
      }
    }
  }
}
