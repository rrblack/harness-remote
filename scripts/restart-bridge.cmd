@echo off
rem Restart the Harness Bridge (hidden). Result: %USERPROFILE%\.harness-remote\restart-last.log
wscript.exe "%~dp0run-hidden.vbs" "%~dp0restart-bridge-logged.ps1"
