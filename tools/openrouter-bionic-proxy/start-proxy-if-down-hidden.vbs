' start-proxy-if-down-hidden.vbs: windowless wrapper for the
' OpenRouterProxyWatchdog scheduled task. Derives its own folder so the
' task does not break if this folder moves.
Dim sh, fso, folder
Set fso = CreateObject("Scripting.FileSystemObject")
folder = fso.GetParentFolderName(WScript.ScriptFullName)
Set sh = CreateObject("WScript.Shell")
sh.Run "powershell.exe -NoProfile -ExecutionPolicy Bypass -File """ & folder & "\start-proxy-if-down.ps1""", 0, False
