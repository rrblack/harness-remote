# install-hidden-startup.ps1
# Points the two Startup entries (Harness Bridge, Bionic) at the hidden launchers, so neither
# pops up at sign-in. Backs up the old shortcuts first. Manual Desktop/Start-menu shortcuts are
# not touched (they stay visible). Then checks Bionic still serves 9222 while minimized.
$ErrorActionPreference = 'Stop'
$dir = Split-Path -Parent $MyInvocation.MyCommand.Path
$startup = [Environment]::GetFolderPath('Startup')
$wscript = Join-Path $env:SystemRoot 'System32\wscript.exe'
$vbs = Join-Path $dir 'run-hidden.vbs'
foreach ($f in @($vbs, (Join-Path $dir 'start-bridge-hidden.ps1'), (Join-Path $dir 'start-bionic-hidden.ps1'))) {
  if (-not (Test-Path $f)) { throw "missing: $f" }
}

# 1. Back up the current Startup shortcuts.
$bak = Join-Path $dir ("startup-backup-{0}" -f (Get-Date -Format 'yyyyMMdd-HHmmss'))
New-Item -ItemType Directory -Force -Path $bak | Out-Null
Get-ChildItem $startup -Filter *.lnk | Where-Object { $_.Name -match 'Bionic|Harness' } | Copy-Item -Destination $bak
Write-Output "backup of old shortcuts: $bak"

# 2. Any other Startup shortcut that launches Bionic.exe directly would still open it full screen.
$wsh = New-Object -ComObject WScript.Shell
$keep = @('Harness Bridge.lnk', 'Bionic (harness port).lnk')
foreach ($l in (Get-ChildItem $startup -Filter *.lnk)) {
  if ($keep -contains $l.Name) { continue }
  $t = $wsh.CreateShortcut($l.FullName).TargetPath
  if ($t -match '\\Bionic\.exe$') {
    Copy-Item $l.FullName $bak
    Remove-Item $l.FullName
    Write-Output "removed extra Bionic startup shortcut: $($l.Name) (copy in backup)"
  }
}

# 3. Rewrite the two entries.
foreach ($pair in @(@('Harness Bridge.lnk', 'start-bridge-hidden.ps1', 'Harness Bridge (hidden, logs to ~\.harness-remote\bridge.log)'),
                    @('Bionic (harness port).lnk', 'start-bionic-hidden.ps1', 'Bionic minimized with the Harness Remote debug port 9222'))) {
  $s = $wsh.CreateShortcut((Join-Path $startup $pair[0]))
  $s.TargetPath = $wscript
  $s.Arguments = ('"{0}" "{1}"' -f $vbs, (Join-Path $dir $pair[1]))
  $s.WorkingDirectory = $dir
  $s.Description = $pair[2]
  $s.Save()
  Write-Output ("set: {0} -> wscript {1}" -f $pair[0], $s.Arguments)
}

# 4. Bionic's own "start at login" (registry Run key) would launch it visible and WITHOUT port 9222.
$run = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run'
$props = Get-ItemProperty -Path $run -ErrorAction SilentlyContinue
if ($props) {
  foreach ($p in $props.PSObject.Properties) {
    if ($p.Name -like 'PS*') { continue }
    if ([string]$p.Value -match 'Bionic\.exe') {
      Add-Content -Path (Join-Path $bak 'run-key-backup.txt') -Value ("{0} = {1}" -f $p.Name, $p.Value)
      Remove-ItemProperty -Path $run -Name $p.Name
      Write-Output ("removed Bionic login item from Run key: {0} (value saved in backup\run-key-backup.txt)" -f $p.Name)
    }
  }
}
$hklm = Get-ItemProperty -Path 'HKLM:\Software\Microsoft\Windows\CurrentVersion\Run' -ErrorAction SilentlyContinue
if ($hklm) { foreach ($p in $hklm.PSObject.Properties) { if ([string]$p.Value -match 'Bionic\.exe') { Write-Output ("NOTE: machine-wide Run entry also starts Bionic: {0} (needs admin to remove)" -f $p.Name) } } }

# 5. Live check on the running Bionic: minimize, confirm it is alive and 9222 still answers, restore.
$code = 'using System; using System.Runtime.InteropServices; public class HrWin2 { [DllImport("user32.dll")] public static extern bool ShowWindow(IntPtr h, int c); }'
Add-Type -TypeDefinition $code
$b = Get-Process Bionic -ErrorAction SilentlyContinue | Where-Object { $_.MainWindowHandle -ne [IntPtr]::Zero } | Select-Object -First 1
if ($b) {
  [HrWin2]::ShowWindow($b.MainWindowHandle, 6) | Out-Null
  Start-Sleep -Seconds 3
  $alive = [bool](Get-Process -Id $b.Id -ErrorAction SilentlyContinue)
  $cdp = $false
  try { $null = Invoke-RestMethod -Uri 'http://127.0.0.1:9222/json/version' -TimeoutSec 5; $cdp = $true } catch {}
  [HrWin2]::ShowWindow($b.MainWindowHandle, 9) | Out-Null   # SW_RESTORE
  Write-Output ("minimize test: Bionic alive={0}, port 9222 answering={1} (window restored)" -f $alive, $cdp)
} else {
  Write-Output 'minimize test skipped: Bionic is not running with a window'
}
$bridge = [bool](Get-NetTCPConnection -LocalPort 8787 -State Listen -ErrorAction SilentlyContinue)
Write-Output ("bridge listening on 8787 now: {0} (the running one is left alone)" -f $bridge)
Write-Output 'DONE. At next sign-in both start in the background; see ~\.harness-remote\startup.log'
