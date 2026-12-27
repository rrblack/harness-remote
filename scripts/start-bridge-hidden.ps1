# start-bridge-hidden.ps1
# Startup helper: run the Harness Bridge with no console window, logging to
# %USERPROFILE%\.harness-remote\bridge.log (+ bridge.err). For manual use keep start-bridge.cmd.
$base = Split-Path -Parent $MyInvocation.MyCommand.Path; $root = Split-Path -Parent $base
$logDir = Join-Path $env:USERPROFILE '.harness-remote'
New-Item -ItemType Directory -Force -Path $logDir | Out-Null
$startup = Join-Path $logDir 'startup.log'
function Log($m) { try { Add-Content -Path $startup -Value ("{0} bridge: {1}" -f (Get-Date -Format s), $m) } catch {} }
if (Get-NetTCPConnection -LocalPort 8787 -State Listen -ErrorAction SilentlyContinue) {
  Log 'already listening on 8787; not starting a second one'
  exit 0
}
$node = (Get-Command node -ErrorAction SilentlyContinue).Source
if (-not $node) { Log 'node not found on PATH'; exit 1 }
# Pin the temp dir (file uploads land in %TEMP%\harness-remote-uploads) so the bridge behaves the
# same no matter which shell environment starts it.
$env:TEMP = Join-Path $env:LOCALAPPDATA 'Temp'
$env:TMP = $env:TEMP
Start-Process -FilePath $node `
  -ArgumentList 'harness-bridge.mjs', '--detached' `
  -WorkingDirectory $root `
  -WindowStyle Hidden `
  -RedirectStandardOutput (Join-Path $logDir 'bridge.log') `
  -RedirectStandardError (Join-Path $logDir 'bridge.err')
Log ("started hidden: {0}" -f $node)
# Bring the Bionic guard back too (hidden; no-op when it already runs). Own console, so nothing
# downstream inherits this caller's stdout handle and outlives the script (the old foreground nested
# powershell kept the caller's pipe open and read as a hung restart).
# Quoted -File path: Start-Process does not quote ArgumentList elements (spaces split the path).
$guardScript = '"{0}"' -f (Join-Path $base 'start-guard-if-down.ps1')
Start-Process -FilePath 'powershell' -ArgumentList '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', $guardScript -WindowStyle Hidden
Log 'guard check done'
exit 0
