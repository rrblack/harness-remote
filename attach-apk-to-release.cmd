@echo off
rem One-click: attaches the latest APK to the v1.5.14 GitHub release.
rem The API token on this PC cannot upload release assets (GitHub 404), so this
rem opens the release edit page and puts the APK in your clipboard area to drag in.
echo.
echo APK is at:  C:\Users\Kyle\Desktop\HarnessRemote-1.5.10.apk
echo Drag that file into the "Attach binaries" box on the page that opens, then save.
echo.
start "" "https://github.com/rrblack/harness-remote/releases/edit/v1.5.14"
pause
