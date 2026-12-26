// bionic-show.cs: fast "show (or start, then show) Bionic" helper for the desktop/taskbar icon.  v7
// Native winexe so an icon click is instant: no PowerShell, no console box.
//
// v7 FIX - the "Opening Bionic… (Ns)" popup kept counting while the window
//   was ALREADY open (2026-12-13 logs, e.g. 02:21: nudge + 9.7 s counter,
//   same hwnd before and after). Root cause: FindMain matched the title
//   EXACTLY ("Bionic"), but Bionic's title is dynamic - "Bionic - <chat>"
//   whenever a chat is open, which is the normal state. The exact match
//   then failed, the launcher falsely logged "window destroyed", nudged
//   the single instance (whose handler SHOWS the window), and the popup
//   counted on while the window sat on screen. v7 identifies the window by
//   immutable signals only (owning process == Bionic.exe AND class ==
//   Chrome_WidgetWin_1 - the same structural signal watcher v6 uses;
//   enumerated 2026-12-13: Bionic has exactly one such top-level window,
//   the helper windows are Chrome_WidgetWin_0/IME/DDE), and confirms
//   "no window" with retries before it ever takes the nudge path.
//
// SAFE by design: only standard user32 window calls. NO hooks of any kind.
//
// v5 CONTRACT (pairs with bionic-watch.cs v5):
//   * The launcher is the ONLY process that SHOWS the window.
//   * While an open is in progress it keeps the flag file fresh (every
//     second); when it exits (success or failure) it DELETES the flag.
//     The watcher never hides while the flag is fresh, so the two cannot
//     stomp on each other.
//   * Fast path (window alive): one atomic SetWindowPlacement show, exit in
//     ~200 ms. No hold. If the user minimizes right after, it sticks.
//   * Rebuild path (X was pressed, or the window was stuck): Bionic's
//     single-instance logic minimizes a freshly rebuilt window late (async,
//     after we show it). A bounded 3 s hold re-asserts the show during that
//     window only, keeping the flag fresh so the watcher stays out. After
//     the hold the window belongs to the user again.
//   * Show and hide are atomic Win32 state changes (SetWindowPlacement) -
//     no restore-flash, no stuck "hidden but minimized" states.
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
  [DllImport("user32.dll")] static extern bool ShowWindow(IntPtr h, int c);
  [DllImport("user32.dll")] static extern bool SetForegroundWindow(IntPtr h);
  [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] static extern bool IsIconic(IntPtr h);
  [DllImport("user32.dll")] static extern bool IsZoomed(IntPtr h);
  [DllImport("user32.dll")] static extern bool SetWindowPos(IntPtr h, IntPtr after, int x, int y, int cx, int cy, uint flags);
  [DllImport("user32.dll")] static extern bool GetWindowPlacement(IntPtr h, ref WINDOWPLACEMENT p);
  [DllImport("user32.dll")] static extern bool SetWindowPlacement(IntPtr h, ref WINDOWPLACEMENT p);

  const int SW_HIDE = 0;
  const int SW_SHOW = 5;
  const int SW_SHOWNORMAL = 1;
  const int SW_SHOWMAXIMIZED = 3;
  const int SW_RESTORE = 9;
  const uint SWP_NOSIZE = 0x0001, SWP_NOMOVE = 0x0002, SWP_NOZORDER = 0x0004, SWP_NOACTIVATE = 0x0010, SWP_SHOWWINDOW = 0x0040;
  [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();
  [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
  [DllImport("kernel32.dll")] static extern uint GetCurrentThreadId();
  [DllImport("user32.dll")] static extern bool AttachThreadInput(uint a, uint b, bool attach);
  [DllImport("user32.dll")] static extern void keybd_event(byte b, byte s, uint f, IntPtr e);

  const byte VK_MENU = 0x12;
  const uint KEYEVENTF_KEYUP = 0x0002;
  const int WAIT_TIMEOUT_MS = 120000;
  const int REBUILD_HOLD_MS = 4000;

  static readonly string ExePath  = @"C:\Users\Kyle\AppData\Local\Programs\Bionic\Bionic.exe";
  static readonly string AppDir   = @"C:\Users\Kyle\Documents\AI Projects\Remote Access App";
  // The helper VBS moved into scripts\ in the 2026-12-13 repo reorg (commit
  // 810f1b3). Point there; the cold-start path (Bionic not running at all)
  // used to look for it in the repo root and would fail to find it.
  static readonly string Launcher = AppDir + @"\scripts\launch-bionic-hidden.vbs";
  static readonly string LogPath  = Path.Combine(
    Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), @".harness-remote\bionic-show.log");
  static readonly string FlagPath = Path.Combine(
    Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), @".harness-remote\show-requested");
  // Written by the watcher at hide time: the window's maximized state. IsZoomed
  // does not survive a minimize, so this file is the source of truth for
  // "was the window maximized when it went away".
  static readonly string MaximizedPath = Path.Combine(
    Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), @".harness-remote\window-maximized");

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

  // True only for windows owned by Bionic.exe. Matching on the title alone also
  // caught other windows titled "Bionic" (e.g. File Explorer open on the Bionic
  // install folder): the icon then "found" that window and did nothing.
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

  // v7: Bionic's main window class, the same immutable structural signal
  // watcher v6 revalidates handles with. Unlike the title it does not change
  // with chat state and does not depend on the target UI thread responding.
  const string ElectronClass = "Chrome_WidgetWin_1";

  // Returns the main Bionic window: prefers visible non-minimized, else hidden/minimized.
  // v7: identified by process + class, NOT by title (the title is dynamic:
  // "Bionic - <chat/project>" while a chat is open, so exact-title matching
  // went blind in exactly the state users are in most of the time).
  static IntPtr FindMain()
  {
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
    return visible != IntPtr.Zero ? visible : any;
  }

  // Confirm-before-act: a single miss does NOT mean the window is gone.
  // Enumeration can blip for a moment (shell/desktop transitions), and a
  // false "no window" must never trigger the nudge path again. Retries
  // briefly; returns Zero only when every attempt missed.
  const int CONFIRM_ATTEMPTS = 5;
  const int CONFIRM_SLEEP_MS = 250;
  static IntPtr FindMainConfirmed(int attempts)
  {
    for (int i = 0; i < attempts; i++)
    {
      IntPtr h = FindMain();
      if (h != IntPtr.Zero)
      {
        if (i > 0) Log("FindMainConfirmed: window found on attempt " + (i + 1));
        return h;
      }
      if (i + 1 < attempts) Thread.Sleep(CONFIRM_SLEEP_MS);
    }
    Log("FindMainConfirmed: no window after " + attempts + " attempts");
    return IntPtr.Zero;
  }

  // SW command that brings a window back in the state the user left it in.
  // PROVEN requirement: Bionic's window is maximized and its normal position
  // is (-1,-1) (it has never been restored to a normal state). Showing it
  // with SW_SHOWNORMAL/SW_RESTORE places it at that invalid position (wrong
  // size, over the taskbar). A maximized window must ALWAYS come back with
  // SW_SHOWMAXIMIZED so Windows uses the real maximized geometry.
  // Use IsZoomed (the reliable maximized API) first; Electron's placement
  // fields report garbage for ptMinimized/ptMaximized, so they are not
  // trusted. IsZoomed goes false after a minimize, so the recorded state
  // (written by the watcher at hide time) is the fallback source of truth.
  static int ShowCmdFor(IntPtr h)
  {
    if (IsZoomed(h)) return SW_SHOWMAXIMIZED; // currently maximized
    try
    {
      if (File.Exists(MaximizedPath) && File.ReadAllText(MaximizedPath).Trim() == "1")
        return SW_SHOWMAXIMIZED;              // was maximized when it went away
    }
    catch { }
    if (IsIconic(h)) return SW_SHOWNORMAL;    // was minimized -> restore to normal
    return SW_SHOW;                           // hidden/normal -> show as-is
  }

  // Show a window in ANY state (visible / iconic / hidden), with verification,
  // preserving its maximized state.
  // Returns true only when the window is verified visible and non-minimized.
  static bool ShowReliable(IntPtr h, int attempts, int sleepMs)
  {
    for (int i = 0; i < attempts; i++)
    {
      bool didAtomic = false;
      WINDOWPLACEMENT p = new WINDOWPLACEMENT();
      p.length = Marshal.SizeOf(typeof(WINDOWPLACEMENT));   // required by Get/SetWindowPlacement
      if (GetWindowPlacement(h, ref p))
      {
        p.flags = 0;
        p.showCmd = ShowCmdFor(h);
        didAtomic = SetWindowPlacement(h, ref p);
      }
      if (!didAtomic)
      {
        ShowWindow(h, ShowCmdFor(h));
      }
      Thread.Sleep(150);
      if (IsWindowVisible(h) && !IsIconic(h))
      {
        Log("ShowReliable: verified visible (showCmd=" + ShowCmdFor(h) + ") after attempt " + (i + 1));
        return true;
      }
      if (i + 1 < attempts) Thread.Sleep(sleepMs);
    }
    // Last resort: show + maximize if the placement says maximized.
    ShowWindow(h, ShowCmdFor(h));
    Thread.Sleep(80);
    if (IsIconic(h)) { ShowWindow(h, ShowCmdFor(h)); Thread.Sleep(80); }
    bool ok = IsWindowVisible(h) && !IsIconic(h);
    Log("ShowReliable: fallback " + (ok ? "succeeded" : "FAILED (h=" + h.ToInt64().ToString("X") + ")"));
    return ok;
  }

  // Bounded hold for the REBUILD path only. Proven from the 13:18 logs:
  // Bionic's single-instance rebuild is two-stage - it creates the window,
  // DESTROYS it ~300 ms later, and creates the real one. So the hold must
  // TRACK the replacement window (re-find every pass), keep the flag fresh
  // (watcher stays out), and re-show whichever incarnation is minimized or
  // hidden. ~4 s covers the observed replacement window; fast path never
  // uses this, so a normal minimize sticks.
  static void RebuildHold(IntPtr initial)
  {
    var sw = Stopwatch.StartNew();
    IntPtr h = initial;
    int reasserts = 0;
    while (sw.ElapsedMilliseconds < REBUILD_HOLD_MS)
    {
      Thread.Sleep(300);
      WriteShowFlag();
      IntPtr cur = FindMain();
      if (cur == IntPtr.Zero) { h = IntPtr.Zero; continue; } // transitioning, wait
      if (cur != h)
      {
        h = cur;
        Log("rebuild hold: window replaced, now tracking hwnd=" + h.ToInt64().ToString("X"));
      }
      if (IsIconic(h) || !IsWindowVisible(h))
      {
        reasserts++;
        if (reasserts > 8) { Log("rebuild hold: giving up after " + reasserts + " re-asserts"); return; }
        Log("rebuild hold: window minimized/hidden by app -> re-showing (" + reasserts + ")");
        ShowReliable(h, 2, 100);
      }
    }
    Log("rebuild hold: done, " + reasserts + " re-assert(s)");
  }

  // Bring the window to the foreground (best effort).
  static void Foreground(IntPtr h)
  {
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
    Log("Foreground: fgIsBionic=" + (GetForegroundWindow() == h));
  }

  // Waits for the window with a small floating "Opening Bionic..." popup (no taskbar entry).
  // ignoreHwnd: skip this specific (stuck) window and wait for a rebuilt one.
  static IntPtr WaitWithPopup(int timeoutMs, int tickMs, bool keepFlagFresh, IntPtr ignoreHwnd)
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
        if (found != IntPtr.Zero && found != ignoreHwnd)
        {
          Log("WaitWithPopup: window appeared after " + (int)sw.ElapsedMilliseconds + "ms (hwnd=" + found.ToInt64().ToString("X") + ")");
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
      // 1) Fast path: window exists (visible, hidden, or minimized).
      //    v7: confirmed with retries. When Bionic is not running at all a
      //    single probe suffices (no process, no window, nothing to find).
      IntPtr h = FindMainConfirmed(running ? CONFIRM_ATTEMPTS : 1);
      if (h != IntPtr.Zero)
      {
        if (IsWindowVisible(h) && !IsIconic(h))
        {
          Log("window already open -> no-op");
          return 0;
        }

        WriteShowFlag();
        try
        {
          if (ShowReliable(h, 5, 250))
          {
            Foreground(h);
            Log("=== done, exit 0 (fast path, no hold, " + T0.ElapsedMilliseconds + "ms) ===");
            return 0;
          }

          // Stuck window: the show could not be verified. Rebuild it.
          Log("fast show failed (window stuck) -> nudging single-instance to rebuild");
          try { Process.Start(ExePath); Log("nudged single-instance (rebuild)"); }
          catch (Exception ex) { Log("nudge failed: " + ex.Message); }

          IntPtr w = WaitWithPopup(90000, 300, true, h);
          if (w != IntPtr.Zero && ShowReliable(w, 5, 250))
          {
            Foreground(w);
            RebuildHold(w);
            Log("=== done, exit 0 (rebuild path, " + T0.ElapsedMilliseconds + "ms) ===");
            return 0;
          }
          Log("=== done, exit 1 (rebuild path failed) ===");
          MessageBox.Show(
            "Bionic rebuilt its window but it could not be brought up.\n\nClick the icon again in a few seconds.",
            "Opening Bionic", MessageBoxButtons.OK, MessageBoxIcon.Warning);
          return 1;
        }
        finally { ClearShowFlag(); }
      }

      // 2) No window (confirmed with retries, v7): start Bionic (hidden) if
      //    dead, else nudge the single instance.
      if (running)
      {
        try { Process.Start(ExePath); Log("window confirmed gone -> nudged single-instance"); }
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
        Log("Bionic was not running -> started hidden via VBS (port 9223)");
      }

      // 3) Wait patiently for the window; show it the moment it appears.
      //    Flag is set so the watcher does not hide the window while we wait.
      WriteShowFlag();
      try
      {
        IntPtr w = WaitWithPopup(WAIT_TIMEOUT_MS, 300, true, IntPtr.Zero);
        if (w != IntPtr.Zero)
        {
          if (ShowReliable(w, 5, 250))
          {
            Foreground(w);
            RebuildHold(w);
            Log("=== done, exit 0 (waited, " + T0.ElapsedMilliseconds + "ms) ===");
            return 0;
          }
          Log("window appeared but would not show -> exit 1");
          MessageBox.Show(
            "Bionic is running, but its window would not appear.\n\nClick the icon again in a few seconds.",
            "Opening Bionic", MessageBoxButtons.OK, MessageBoxIcon.Warning);
          return 1;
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
