// bionic-quit.cs: real quit for Bionic (kills all Bionic processes).
// Use when you actually want Bionic OFF (updates, shutdown, restart).
// Normal "closing" is minimize (auto-hidden); this is the hard stop.
// Build:
//   "C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe" /nologo /target:winexe ^
//     /reference:System.Windows.Forms.dll /reference:System.Drawing.dll ^
//     /out:bionic-quit.exe bionic-quit.cs
using System;
using System.Diagnostics;
using System.IO;
using System.Windows.Forms;

class BionicQuit
{
  static readonly string LogPath = Path.Combine(
    Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), @".harness-remote\bionic-quit.log");

  static void Log(string msg)
  {
    try
    {
      File.AppendAllText(LogPath, DateTime.Now.ToString("HH:mm:ss.fff") + " " + msg + Environment.NewLine);
    }
    catch { }
  }

  static int Main(string[] args)
  {
    bool silent = false;
    for (int i = 0; i < args.Length; i++) if (args[i] == "-y") silent = true;

    if (!silent)
    {
      var r = MessageBox.Show(
        "Quit Bionic completely?\n\nThis kills all Bionic processes. Running agent sessions in it will be interrupted.",
        "Bionic", MessageBoxButtons.YesNo, MessageBoxIcon.Question);
      if (r != DialogResult.Yes) { Log("user cancelled"); return 1; }
    }

    int killed = 0;
    foreach (var p in Process.GetProcessesByName("Bionic"))
    {
      try { p.Kill(); killed++; } catch { }
    }
    Log("killed " + killed + " Bionic processes (silent=" + silent + ")");
    return 0;
  }
}
