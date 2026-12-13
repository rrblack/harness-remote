' run-hidden.vbs: run a PowerShell script with no window at all (used by the Startup shortcuts).
'   wscript.exe run-hidden.vbs "C:\path\script.ps1"
If WScript.Arguments.Count < 1 Then WScript.Quit 1
Set sh = CreateObject("WScript.Shell")
sh.Run "powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File """ & WScript.Arguments(0) & """", 0, False
