$sh = New-Object -ComObject WScript.Shell
$desktop = Join-Path $env:USERPROFILE 'Desktop'
$lnk = Join-Path $desktop 'Bionic Quit.lnk'
$s = $sh.CreateShortcut($lnk)
$s.TargetPath = 'C:\Users\Kyle\Documents\Claude Projects\Remote Access App\bionic-quit.exe'
$s.IconLocation = 'C:\Users\Kyle\AppData\Local\Programs\Bionic\Bionic.exe,0'
$s.WorkingDirectory = 'C:\Users\Kyle\Documents\Claude Projects\Remote Access App'
$s.Description = 'Really quit Bionic (kills all processes). Normal close is minimize.'
$s.Save()
Write-Output "created: $lnk"
