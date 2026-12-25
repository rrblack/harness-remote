# start-guard-if-down.ps1
# Starts the Bionic guard hidden when it is not running. Idempotent: the guard's
# pipe name is a lock, so a second instance exits by itself; this script also
# checks for an existing --guard process first. Call it from any bridge start
# script so manual restarts do not leave the permission guard down.
$base = Split-Path -Parent $MyInvocation.MyCommand.Path; $root = Split-Path -Parent $base
$node = (Get-Command node -ErrorAction SilentlyContinue).Source
$driver = 'C:\Users\Kyle\Documents\AI Projects\Remote Access App\guard\bionic-driver.mjs'
$injector = Join-Path $root 'hide-confirm-card.mjs'
# The confirm-card injector is idempotent too: one instance hides the per-command card; extra instances would just idle.
$injUp = @(Get-CimInstance Win32_Process -Filter "Name='node.exe'" -ErrorAction SilentlyContinue |
  Where-Object { $_.CommandLine -match 'hide-confirm-card.mjs' })
# Redirect output: an unredirected child inherits this script's stdout, which can hold an
# Out-File pipeline (restart-bridge-logged.ps1) open forever and look like a hang.
$logDir = Join-Path $env:USERPROFILE '.harness-remote'
if (-not $injUp.Count) { if ($node -and (Test-Path $injector)) { Start-Process -FilePath $node -ArgumentList ('"{0}"' -f $injector) -WindowStyle Hidden -RedirectStandardOutput (Join-Path $logDir 'injector.out.log') -RedirectStandardError (Join-Path $logDir 'injector.err.log') } }
$guardUp = @(Get-CimInstance Win32_Process -Filter "Name='node.exe'" -ErrorAction SilentlyContinue |
  Where-Object { $_.CommandLine -match 'bionic-driver\.mjs' } |
  Where-Object { $_.CommandLine -match '--guard' })
if ($guardUp.Count) { exit 0 }
if (-not $node -or -not (Test-Path $driver)) { exit 0 }
Start-Process -FilePath $node -ArgumentList ('"{0}"' -f $driver), '--guard' -WindowStyle Hidden -RedirectStandardOutput (Join-Path $logDir 'guard.out.log') -RedirectStandardError (Join-Path $logDir 'guard.err.log')
exit 0
