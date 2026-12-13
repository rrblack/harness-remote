$sh = New-Object -ComObject WScript.Shell
$icon = 'C:\Users\Kyle\AppData\Local\Programs\Bionic\Bionic.exe,0'
$dirs = @(
  (Join-Path $env:USERPROFILE 'Desktop'),
  (Join-Path $env:APPDATA 'Microsoft\Windows\Start Menu\Programs'),
  (Join-Path $env:APPDATA 'Microsoft\Internet Explorer\Quick Launch\User Pinned\TaskBar')
)
foreach ($d in $dirs) {
  if (-not (Test-Path $d)) { continue }
  foreach ($f in Get-ChildItem -Path $d -Filter Bionic*.lnk) {
    $s = $sh.CreateShortcut($f.FullName)
    $s.IconLocation = $icon
    $s.Save()
    Write-Output ("FIXED: " + $f.FullName + " -> icon=" + $s.IconLocation)
  }
}
