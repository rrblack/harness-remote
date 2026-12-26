# restart-bridge.ps1
# Scoped bridge restart. Kills ONLY the harness bridge and bionic-driver node processes (matched by
# command line), refuses to run while a live vibe/Claude session is running (a restart would kill it),
# waits for port 8787 to free, starts the bridge hidden, brings the Bionic guard back, and verifies.
$ErrorActionPreference = 'Stop'
$base = Split-Path -Parent $MyInvocation.MyCommand.Path; $root = Split-Path -Parent $base
$logDir = Join-Path $env:USERPROFILE '.harness-remote'
function Log($m) { try { Add-Content -Path (Join-Path $logDir 'startup.log') -Value ("{0} restart-bridge: {1}" -f (Get-Date -Format s), $m) } catch {} }
function Port8787 { [bool](Get-NetTCPConnection -LocalPort 8787 -State Listen -ErrorAction SilentlyContinue) }

# 1. Protect live Claude/vibe sessions: the bridge hosts them, a restart kills their child processes.
$live = @(Get-CimInstance Win32_Process -Filter "Name='python.exe'" -ErrorAction SilentlyContinue |
  Where-Object { $_.CommandLine -match 'claude_cli\.py' })
if ($live.Count) {
  $ids = (($live | ForEach-Object { $_.ProcessId }) -join ', ')
  Write-Host "ABORT: live vibe session(s) running (PID $ids). Stop them first (node delegate.mjs stop <id>), then restart."
  Log "ABORT: live vibe session(s) running (PID $ids)"
  exit 1
}

# 2. Stop bridge + drivers (command-line matched; nothing else is touched).
# Snapshot first, then Stop-Process -Force one PID at a time, children before parents. Never
# taskkill /T here: it waits on the whole tree, and with the guard running that stalls
# indefinitely (a descendant holding a CDP evaluate / pipe never lets it return), leaving the
# bridge dead and this script hung. Stop-Process -Force is TerminateProcess on one PID only;
# repeat passes so a parent dying first cannot orphan its children, and cap the whole thing
# so one stuck PID can never hold the restart hostage.
$stopped = @()
$killDeadline = (Get-Date).AddSeconds(15)
while ((Get-Date) -lt $killDeadline) {
  $targets = @(Get-CimInstance Win32_Process -Filter "Name='node.exe'" -ErrorAction SilentlyContinue |
    Where-Object { $_.CommandLine -match 'harness-bridge\.mjs|bionic-driver\.mjs' })
  if (-not $targets.Count) { break }
  $targetIds = @($targets.ProcessId)
  $targets | Sort-Object { if ($targetIds -contains $_.ParentProcessId) { 0 } else { 1 } } | ForEach-Object {
    $stopped += [string]$_.ProcessId
    Write-Host "Stopping $($_.ProcessId) ($($_.CommandLine.Substring(0, [Math]::Min(60, $_.CommandLine.Length))))"
    try { Stop-Process -Id $_.ProcessId -Force -ErrorAction Stop } catch { Write-Host "  already gone or denied: $($_.Exception.Message)" }
  }
  Start-Sleep -Milliseconds 300
}
$survivors = @(Get-CimInstance Win32_Process -Filter "Name='node.exe'" -ErrorAction SilentlyContinue |
  Where-Object { $_.CommandLine -match 'harness-bridge\.mjs|bionic-driver\.mjs' })
if ($survivors.Count) { Log ("still alive after kill passes: {0}" -f ($survivors.ProcessId -join ',')) }
if ($stopped.Count) { Log ("stopped: {0}" -f ($stopped -join ',')) } else { Log 'nothing to stop' }

# 3. Wait for 8787 to free (max ~10 s).
for ($i = 0; $i -lt 20; $i++) { if (-not (Port8787)) { break }; Start-Sleep -Milliseconds 500 }
if (Port8787) { Write-Host 'ABORT: port 8787 still in use. Not starting.'; Log 'ABORT: port 8787 still in use'; exit 1 }

# 4. Start the bridge hidden in its OWN console (its own script refuses if 8787 got bound again
# meanwhile). A foreground nested powershell would share this shell's stdout handle with everything
# it spawns, and any child that outlives the script keeps the caller's pipe open, which reads as a
# dead restart for two minutes; Start-Process gives the child a fresh console instead.
# Quoted -File path: Start-Process does not quote ArgumentList elements, and this tree lives under
# 'AI Projects\Remote Access App' (spaces split the unquoted path).
$hiddenPath = '"{0}"' -f (Join-Path $base 'start-bridge-hidden.ps1')
Start-Process -FilePath 'powershell' -ArgumentList '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', $hiddenPath -WindowStyle Hidden

# 5. Bring the Bionic guard back (it died with the node processes; Bionic itself is untouched).
$node = (Get-Command node -ErrorAction SilentlyContinue).Source
$driver = 'C:\Users\Kyle\Documents\AI Projects\Remote Access App\guard\bionic-driver.mjs'
Start-Sleep -Seconds 1
$guardUp = @(Get-CimInstance Win32_Process -Filter "Name='node.exe'" -ErrorAction SilentlyContinue |
  Where-Object { $_.CommandLine -match 'bionic-driver\.mjs' } |
  Where-Object { $_.CommandLine -match '--guard' })
if (-not $guardUp.Count) {
  if ($node -and (Test-Path $driver)) {
    Start-Process -FilePath $node -ArgumentList ('"{0}"' -f $driver), '--guard' -WindowStyle Hidden -RedirectStandardOutput (Join-Path $logDir 'guard.out.log') -RedirectStandardError (Join-Path $logDir 'guard.err.log')
    Log 'guard restarted'
  }
}

# 5b. Bring the confirm-card injector back (same idempotent pattern as the guard).
$injector = Join-Path $root 'hide-confirm-card.mjs'
$injUp = @(Get-CimInstance Win32_Process -Filter "Name='node.exe'" -ErrorAction SilentlyContinue |
  Where-Object { $_.CommandLine -match 'hide-confirm-card.mjs' })
if (-not $injUp.Count) {
  if ($node -and (Test-Path $injector)) {
    Start-Process -FilePath $node -ArgumentList ('"{0}"' -f $injector) -WindowStyle Hidden -RedirectStandardOutput (Join-Path $logDir 'injector.out.log') -RedirectStandardError (Join-Path $logDir 'injector.err.log')
    Log 'confirm-card injector restarted'
  }
}

# 6. Verify, bounded: the bridge binds a second or two after its start.
$ok = $false
for ($i = 0; $i -lt 15; $i++) {
  try { $c = New-Object Net.Sockets.TcpClient; $c.Connect('127.0.0.1', 8787); $c.Close(); $ok = $true; break } catch {}
  Start-Sleep -Milliseconds 1000
}
Write-Host ("bridge up on 8787: {0}" -f $ok)
Log ("bridge up on 8787: {0}" -f $ok)
if (-not $ok) { exit 1 }
exit 0
