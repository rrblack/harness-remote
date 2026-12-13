# start-guard-if-down.ps1
# Starts the Bionic guard hidden when it is not running. Idempotent: the guard's
# pipe name is a lock, so a second instance exits by itself; this script also
# checks for an existing --guard process first. Call it from any bridge start
# script so manual restarts do not leave the permission guard down.
$base = Split-Path -Parent $MyInvocation.MyCommand.Path; $root = Split-Path -Parent $base
$node = (Get-Command node -ErrorAction SilentlyContinue).Source
$driver = Join-Path $root 'bionic-driver.mjs'
$injector = Join-Path $root 'hide-confirm-card.mjs'
# The confirm-card injector is idempotent too: one instance hides the per-command card; extra instances would just idle.
$injUp = @(Get-CimInstance Win32_Process -Filter "Name='node.exe'" -ErrorAction SilentlyContinue |
  Where-Object { $_.CommandLine -match 'hide-confirm-card.mjs' })
if (-not $injUp.Count) { if ($node -and (Test-Path $injector)) { Start-Process -FilePath $node -ArgumentList ('"{0}"' -f $injector) -WindowStyle Hidden } }
$guardUp = @(Get-CimInstance Win32_Process -Filter "Name='node.exe'" -ErrorAction SilentlyContinue |
  Where-Object { $_.CommandLine -match 'bionic-driver\.mjs' } |
  Where-Object { $_.CommandLine -match '--guard' })
if ($guardUp.Count) { exit 0 }
if (-not $node -or -not (Test-Path $driver)) { exit 0 }
Start-Process -FilePath $node -ArgumentList ('"{0}"' -f $driver), '--guard' -WindowStyle Hidden
exit 0
