@echo off
rem verify-delegate.cmd: live check that a delegated Claude run streams through the bridge.
rem Spends a few cents (sonnet, medium effort). Watch it appear in the phone app while it runs.
cd /d "%~dp0.."
node delegate.mjs start --cwd "%~dp0.." --model sonnet --effort medium --title "Delegate smoke test" --prompt "Without using any tools, work out (17*23) + (19*29) step by step, then reply with one line: RESULT <number>." > "%TEMP%\delegate-start.txt"
type "%TEMP%\delegate-start.txt"
for /f "tokens=2" %%i in ('findstr /b "SESSION" "%TEMP%\delegate-start.txt"') do set SID=%%i
if "%SID%"=="" ( echo FAILED to start & pause & exit /b 1 )
:loop
node delegate.mjs wait %SID% --secs 60
if %errorlevel%==3 goto loop
echo.
node delegate.mjs result %SID%
echo.
echo Expected: [thinking] lines above, and RESULT 942. The session "Delegate smoke test" is in the app.
pause
