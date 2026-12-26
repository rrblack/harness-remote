# restart-bridge-logged.ps1
# Runs restart-bridge.ps1 and records the process/port picture before and after to
# %USERPROFILE%\.harness-remote\restart-last.log. Launch with restart-bridge.cmd (hidden).
# No pipelines anywhere: the restart runs as its own process (detached, polled by PID) with output
# redirected to a file. An in-process (& ... *>&1 | Out-File) pipeline waits on every child that
# inherits the stdout handle - and the bridge/guard are long-lived children - so the logger
# lingered forever after a successful restart.
$base = Split-Path -Parent $MyInvocation.MyCommand.Path
$logDir = Join-Path $env:USERPROFILE '.harness-remote'
$out = Join-Path $logDir 'restart-last.log'
function LogLine($s) { Add-Content -Path $out -Value $s -Encoding utf8 }
function Snap($label) {
  LogLine "=== $label $(Get-Date -Format s)"
  LogLine ("port 8787 owner(s): " + ((Get-NetTCPConnection -LocalPort 8787 -State Listen -ErrorAction SilentlyContinue | ForEach-Object { $_.OwningProcess }) -join ','))
  Get-CimInstance Win32_Process -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -in @('node.exe','python.exe','py.exe') -and $_.CommandLine -match 'harness-bridge|bionic-driver|claude_cli|delegate' } |
    ForEach-Object { LogLine ("{0} (parent {1}) {2}" -f $_.ProcessId, $_.ParentProcessId, $_.CommandLine) }
}
Snap 'before'
LogLine "=== stopping vibe processes of IDLE sessions (busy ones are left; restart-bridge.ps1 then aborts as designed)"
$idle = @()
try {
  # node parses the (large) sessions.json reliably; Windows PowerShell's ConvertFrom-Json can choke on it.
  $sj = Join-Path $env:USERPROFILE '.harness-remote\sessions.json'
  # No double quotes in the script: Windows PowerShell mangles them when passing args to node.
  $js = 'const s=JSON.parse(require(`fs`).readFileSync(process.argv[1],`utf8`));console.log(s.filter(x=>x.harness===`vibe`&&x.state===`idle`).map(x=>x.id).join(`,`))'
  $idle = @((& node -e $js $sj) -split ',' | Where-Object { $_ })
  LogLine ("idle vibe sessions: " + ($idle -join ','))
} catch { LogLine "could not read sessions.json: $_" }
Get-CimInstance Win32_Process -ErrorAction SilentlyContinue |
  Where-Object { $_.Name -in @('python.exe','py.exe') -and $_.CommandLine -match 'claude_cli\.py' } |
  ForEach-Object {
    if ($_.CommandLine -match 'harness-remote-([0-9a-f]+)' -and $idle -contains $Matches[1]) {
      LogLine ("stopping {0} ({1}, session {2}: idle)" -f $_.ProcessId, $_.Name, $Matches[1])
      Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue
    } else { LogLine ("leaving {0} ({1}): session not idle or unknown" -f $_.ProcessId, $_.Name) }
  }
Start-Sleep -Seconds 1
LogLine "=== restart-bridge.ps1"
# Launch detached and poll by PID. Start-Process -Wait also waits on redirected-stream
# handles held by descendants (bridge/guard are long-lived), which never close - that is
# what kept this logger alive after a successful restart.
$rbOut = Join-Path $logDir 'restart-bridge-run.log'
# The -File path must arrive quoted: Start-Process joins ArgumentList with spaces and does NOT
# quote elements, so an unquoted path under 'AI Projects\Remote Access App' splits at the first
# space and powershell sees '-File C:\Users\Kyle\Documents\AI' (no .ps1 extension -> instant exit).
$rbPath = '"{0}"' -f (Join-Path $base 'restart-bridge.ps1')
$proc = Start-Process -FilePath 'powershell.exe' -ArgumentList '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', $rbPath -PassThru -WindowStyle Hidden -RedirectStandardOutput $rbOut -RedirectStandardError (Join-Path $logDir 'restart-bridge-run.err.log')
$deadline = (Get-Date).AddSeconds(60)
while ((Get-Date) -lt $deadline -and (Get-Process -Id $proc.Id -ErrorAction SilentlyContinue)) { Start-Sleep -Milliseconds 250 }
if (Get-Process -Id $proc.Id -ErrorAction SilentlyContinue) { LogLine "restart-bridge.ps1 still running after 60s; leaving it" }
Get-Content $rbOut -ErrorAction SilentlyContinue | ForEach-Object { LogLine $_ }
Start-Sleep -Seconds 2
Snap 'after'
