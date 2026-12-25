# deploy-guard.ps1: pushes the repo's bionic-driver.mjs into the guard's stable home
# (Remote Access App\guard). The guard and every driver the bridge spawns run from
# there, so an erased Downloads clone cannot take the runtime down. Run after any
# driver/guard change, then restart the bridge with scripts/restart-bridge.ps1.
$base = Split-Path -Parent $MyInvocation.MyCommand.Path
$repo = Split-Path -Parent $base
$guard = 'C:\Users\Kyle\Documents\AI Projects\Remote Access App\guard'
if (-not (Test-Path $guard)) { New-Item -ItemType Directory -Path $guard | Out-Null }
Copy-Item (Join-Path $repo 'bionic-driver.mjs') (Join-Path $guard 'bionic-driver.mjs') -Force
Write-Host ("guard driver synced to " + $guard)