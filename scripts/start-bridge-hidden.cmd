@echo off
rem Restart the Harness Bridge the same way the Startup shortcut does (hidden, logs to %USERPROFILE%\.harness-remote\bridge.log)
wscript.exe "%~dp0run-hidden.vbs" "%~dp0start-bridge-hidden.ps1"
