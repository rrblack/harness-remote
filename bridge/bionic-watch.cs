// bionic-watch.cs: background window watchdog for Bionic.
//
// SAFE by design: plain polling of window/process state. NO hooks of any kind.
//
// Why it exists: Bionic's X button DESTROYS its main window (the process stays alive).
// A destroyed window takes seconds to minutes to recreate on a single-instance nudge,
// and a destroyed window that never comes back makes the desktop icon look dead.
// This watcher runs hidden at boot; if Bionic is running but its main window is gone
// (and Bionic is past its boot window), it nudges the single instance so the window
// gets recreated. bionic-show.exe then finds it instantly.
//
// Single instance (named mutex). No window, no console, no taskbar entry.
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

  static int Main()
  {
    bool newMutex;
    using (var mx = new Mutex(true, "harness-bionic-watch-single-instance", out newMutex))
    {
      if (!newMutex) { Log("another watcher is already running; exiting"); return 0; }
      Log("watcher started (pid=" + Process.GetCurrentProcess().Id + ")");

      DateTime lastNudge = DateTime.MinValue;
      while (true)
      {
        try
        {
          DateTime oldest;
          if (BionicRunning(out oldest))
          {
            // Give Bionic a full boot window (45 s) before interfering.
            bool booting = (DateTime.Now - oldest).TotalSeconds < 45;
            if (!booting && FindMain() == IntPtr.Zero &&
                (DateTime.Now - lastNudge).TotalSeconds > 20)
            {
              lastNudge = DateTime.Now;
              Process.Start(ExePath);
              Log("window missing while Bionic running -> nudged single-instance");
            }
          }
        }
        catch (Exception ex) { Log("loop error: " + ex.Message); }
        Thread.Sleep(500);
      }
    }
  }
}
