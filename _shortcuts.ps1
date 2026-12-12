$sh = New-Object -ComObject WScript.Shell
$dirs = @(
  (Join-Path $env:USERPROFILE 'Desktop'),
  (Join-Path $env:APPDATA 'Microsoft\Windows\Start Menu\Programs'),
  (Join-Path $env:APPDATA 'Microsoft\Internet Explorer\Quick Launch\User Pinned\TaskBar')
)
foreach ($d in $dirs) {
  if (-not (Test-Path $d)) { continue }
  Get-ChildItem -Path $d -Filter *.lnk | ForEach-Object {
    $s = $sh.CreateShortcut($_.FullName)
    Write-Output ("DIR=" + (Split-Path $d -Leaf) + " | " + $_.Name + " | target=" + $s.TargetPath + " | args=" + $s.Arguments + " | icon=" + $s.IconLocation + " | workdir=" + $s.WorkingDirectory)
  }
}
