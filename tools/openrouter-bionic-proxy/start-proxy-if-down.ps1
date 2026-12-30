# start-proxy-if-down.ps1
# Idempotent hidden starter for the OpenRouter proxy, mirroring
# nanogpt-bionic-proxy/start-proxy-if-down.ps1: if a node.exe running THIS
# folder's proxy.cjs already exists, exit 0. Otherwise start it hidden
# and log the launch. The match is pinned to this folder's full path so
# the DeepSeek (8789) and Kimi (8790) proxies never count as "already up".
$base = Split-Path -Parent $MyInvocation.MyCommand.Path
$node = (Get-Command node -ErrorAction SilentlyContinue).Source
$proxy = Join-Path $base 'proxy.cjs'
$log = Join-Path $base 'autostart.log'
try { Add-Content -Path $log -Value ("{0} launch attempt" -f (Get-Date -Format s)) } catch {}

$up = @(Get-CimInstance Win32_Process -Filter "Name='node.exe'" -ErrorAction SilentlyContinue |
  Where-Object { $_.CommandLine -and ($_.CommandLine -like "*$proxy*" -or $_.CommandLine -like '*openrouter-bionic-proxy[\\/]proxy.cjs*') })
if ($up.Count) { exit 0 }
if (-not $node -or -not (Test-Path $proxy)) { exit 0 }

$proc = Start-Process -FilePath $node -ArgumentList ('"{0}"' -f $proxy) -WindowStyle Hidden `
  -RedirectStandardOutput (Join-Path $base 'proxy.log') `
  -RedirectStandardError (Join-Path $base 'proxy.err.log') -PassThru
try { Set-Content -Path (Join-Path $base 'proxy.pid') -Value $proc.Id } catch {}
try { Add-Content -Path $log -Value ("{0} started pid={1}" -f (Get-Date -Format s), $proc.Id) } catch {}
exit 0
