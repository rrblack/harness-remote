# restart-bridge-logged.ps1
# Runs restart-bridge.ps1 and records the process/port picture before and after to
# %USERPROFILE%\.harness-remote\restart-last.log. Launch with restart-bridge.cmd (hidden).
$base = Split-Path -Parent $MyInvocation.MyCommand.Path
$out = Join-Path $env:USERPROFILE '.harness-remote\restart-last.log'
function Snap($label) {
  "=== $label $(Get-Date -Format s)"
  "port 8787 owner(s): " + ((Get-NetTCPConnection -LocalPort 8787 -State Listen -ErrorAction SilentlyContinue | ForEach-Object { $_.OwningProcess }) -join ',')
  Get-CimInstance Win32_Process -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -in @('node.exe','python.exe','py.exe') -and $_.CommandLine -match 'harness-bridge|bionic-driver|claude_cli|delegate' } |
    ForEach-Object { "{0} (parent {1}) {2}" -f $_.ProcessId, $_.ParentProcessId, $_.CommandLine }
}
& {
  Snap 'before'
  "=== stopping vibe processes of IDLE sessions (busy ones are left; restart-bridge.ps1 then aborts as designed)"
  $idle = @()
  try {
    # node parses the (large) sessions.json reliably; Windows PowerShell's ConvertFrom-Json can choke on it.
    $sj = Join-Path $env:USERPROFILE '.harness-remote\sessions.json'
    # No double quotes in the script: Windows PowerShell mangles them when passing args to node.
    $js = 'const s=JSON.parse(require(`fs`).readFileSync(process.argv[1],`utf8`));console.log(s.filter(x=>x.harness===`vibe`&&x.state===`idle`).map(x=>x.id).join(`,`))'
    $idle = @((& node -e $js $sj) -split ',' | Where-Object { $_ })
    "idle vibe sessions: " + ($idle -join ',')
  } catch { "could not read sessions.json: $_" }
  Get-CimInstance Win32_Process -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -in @('python.exe','py.exe') -and $_.CommandLine -match 'claude_cli\.py' } |
    ForEach-Object {
      if ($_.CommandLine -match 'harness-remote-([0-9a-f]+)' -and $idle -contains $Matches[1]) {
        "stopping {0} ({1}, session {2}: idle)" -f $_.ProcessId, $_.Name, $Matches[1]
        Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue
      } else { "leaving {0} ({1}): session not idle or unknown" -f $_.ProcessId, $_.Name }
    }
  Start-Sleep -Seconds 1
  "=== restart-bridge.ps1"
  & (Join-Path $base 'restart-bridge.ps1') *>&1
  "exit code: $LASTEXITCODE"
  Start-Sleep -Seconds 2
  Snap 'after'
} *>&1 | Out-File -FilePath $out -Encoding utf8
