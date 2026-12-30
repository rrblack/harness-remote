# install-proxy-watchdog.ps1
# Registers OpenRouterProxyWatchdog (logon + every 5 min, hidden VBS wrapper),
# the same shape as NanoGPTProxyWatchdog / HarnessGuardWatchdog.
#   powershell -ExecutionPolicy Bypass -File install-proxy-watchdog.ps1
#   powershell -ExecutionPolicy Bypass -File install-proxy-watchdog.ps1 -Remove
param([switch]$Remove)
$ErrorActionPreference = 'Stop'
$base = Split-Path -Parent $MyInvocation.MyCommand.Path
$taskName = 'OpenRouterProxyWatchdog'
if ($Remove) {
  Unregister-ScheduledTask -TaskName $taskName -Confirm:$false -ErrorAction SilentlyContinue
  Write-Host "$taskName removed"
  exit 0
}
$user = [Environment]::UserDomainName + '\' + [Environment]::UserName
$action = New-ScheduledTaskAction -Execute 'wscript.exe' -Argument ("//B //nologo `"{0}`"" -f (Join-Path $base 'start-proxy-if-down-hidden.vbs'))
$logon = New-ScheduledTaskTrigger -AtLogOn -User $user
# No -User here: it makes the repetition parameter set ambiguous.
$repeat = New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(1) `
  -RepetitionInterval (New-TimeSpan -Minutes 5) -RepetitionDuration (New-TimeSpan -Days 365)
$settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable
$principal = New-ScheduledTaskPrincipal -UserId $user -LogonType Interactive -RunLevel Limited
Register-ScheduledTask -TaskName $taskName -Action $action -Trigger @($logon, $repeat) -Settings $settings -Principal $principal `
  -Description 'Starts the OpenRouter backup proxy (127.0.0.1:8791) if not already running.' -Force | Out-Null
$task = Get-ScheduledTask -TaskName $taskName
Write-Host "$taskName installed (state: $($task.State), triggers: $($task.Triggers.Count))"
