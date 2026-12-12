@echo off
title Bionic CDP backdoor test
echo.
echo THIS WILL CLOSE BIONIC (and any open chat sessions in it).
echo It then relaunches Bionic with a debug port and probes it.
echo.
set /p GO=Continue? (y/N):
if /i not "%GO%"=="y" exit /b 1

taskkill /IM Bionic.exe /F >nul 2>&1
timeout /t 3 /nobreak >nul
start "" "C:\Users\Kyle\AppData\Local\Programs\Bionic\Bionic.exe" --remote-debugging-port=9222
echo Waiting for Bionic to start...
timeout /t 10 /nobreak >nul
echo.
echo --- Debug endpoint probe (http://127.0.0.1:9222/json/version) ---
curl -s --max-time 5 http://127.0.0.1:9222/json/version
echo.
echo --- Open tabs (http://127.0.0.1:9222/json/list) ---
curl -s --max-time 5 http://127.0.0.1:9222/json/list
echo.
echo If you see JSON above, the CDP backdoor is OPEN.
echo If the probe printed nothing, it is CLOSED.
echo.
pause
