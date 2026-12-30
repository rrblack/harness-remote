' launch-bionic-hidden.vbs: start Bionic with the harness debug port, initial window state SW_HIDE.
'   wscript.exe launch-bionic-hidden.vbs
' If Bionic is already running, this is a no-op single-instance handoff.
Set sh = CreateObject("WScript.Shell")
sh.Run """C:\Users\Kyle\AppData\Local\Programs\Bionic\Bionic.exe"" --remote-debugging-port=9224", 0, False

