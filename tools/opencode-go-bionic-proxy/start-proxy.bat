@echo off
cd /d "%~dp0"
node proxy.cjs
if errorlevel 1 pause
