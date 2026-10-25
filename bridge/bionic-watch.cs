// bionic-watch.cs: background window manager for Bionic.
//
// SAFE by design: plain polling + standard cross-process Win32 window/menu calls.
// NO hooks, NO code injection into Bionic.
//
// What it does (runs hidden at boot, single-instance mutex):
//   1. Disables the X (close) button on Bionic's window by removing SC_CLOSE from its
//      system menu. This prevents the one thing that destroys the window (and makes
//      re-open take ~9 s for Bionic to rebuild). If Bionic ever re-adds it, this
//      re-removes it. (Reversibility: kill this watcher + restart Bionic = normal X.)
//   2. Minimize-to-hide: the instant the window is minimized, it is SW_HIDE'd so it
//      leaves the taskbar entirely. Icon click then re-shows it in ~150 ms.
//   3. Rebuild nudge: if Bionic is running but has NO window (e.g. Alt+F4 destroyed it),
//      nudge the single instance so the window recreates.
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
  [DllImport("user32.dll")] static extern IntPtr GetSystemMenu(IntPtr h, bool rebuild);
  [DllImport("user32.dll")] static extern bool RemoveMenu(IntPtr m, uint pos, uint flags);

  const uint SC_CLOSE = 0xF020;
  const uint MF_BYCOMMAND = 0;
  const int SW_HIDE = 0;

  static readonly string ExePath = @"C:\Users\Kyle\AppData\Local\Programs\Bionic\Bionic.exe";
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

  // Removes SC_CLOSE from the window's system menu -> X button greys out.
  // Returns true if an item was actually removed (i.e. it had been (re)enabled).
  static bool DisableClose(IntPtr h)
  {
    IntPtr menu = GetSystemMenu(h, false);
    if (menu == IntPtr.Zero) return false;
    return RemoveMenu(menu, SC_CLOSE, MF_BYCOMMAND);
  }

  static int Main()
  {
    bool newMutex;
    using (var mx = new Mutex(true, "harness-bionic-watch-single-instance", out newMutex))
    {
      if (!newMutex) { Log("another watcher is already running; exiting"); return 0; }
      Log("watcher v2 started (pid=" + Process.GetCurrentProcess().Id + ")");

      DateTime lastNudge = DateTime.MinValue;
      IntPtr lastHwnd = new IntPtr(-1);
      while (true)
      {
        try
        {
          DateTime oldest;
          if (BionicRunning(out oldest))
          {
            IntPtr h = FindMain();
            bool booting = (DateTime.Now - oldest).TotalSeconds < 45;

            if (h == IntPtr.Zero)
            {
              lastHwnd = IntPtr.Zero;
              if (!booting && (DateTime.Now - lastNudge).TotalSeconds > 20)
              {
                lastNudge = DateTime.Now;
                Process.Start(ExePath);
                Log("window missing while Bionic running -> nudged single-instance");
              }
            }
            else
            {
              if (h != lastHwnd)
              {
                lastHwnd = h;
                if (DisableClose(h)) Log("new window " + h.ToInt64().ToString("X") + " -> close button disabled");
              }
              else
              {
                if (DisableClose(h)) Log("close button was re-enabled by Bionic -> disabled again");
              }
              if (IsIconic(h))
              {
                ShowWindow(h, SW_HIDE);
                Log("window minimized -> hidden (left taskbar)");
              }
            }
          }
          else
          {
            lastHwnd = IntPtr.Zero;
          }
        }
        catch (Exception ex) { Log("loop error: " + ex.Message); }
        Thread.Sleep(400);
      }
    }
  }
}
