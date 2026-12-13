# Clicks Bionic's native "Move Project to Trash?" confirm dialog so project deletes
# started from the phone can finish without anyone touching the PC. The dialog only
# exists while the bridge's moveProjectToTrash call is pending, so this waits for it.
# Win32 (EnumWindows/EnumChildWindows + BM_CLICK): UIAutomation does not see the dialog.
# Usage: powershell -NoProfile -ExecutionPolicy Bypass -File trash-clicker.ps1 [waitSeconds]
param([int]$WaitSeconds = 45)

Add-Type @"
using System;
using System.Text;
using System.Runtime.InteropServices;
using System.Collections.Generic;
public class TrashClick {
  public delegate bool EnumProc(IntPtr hWnd, IntPtr lParam);
  [DllImport("user32.dll")] public static extern bool EnumWindows(EnumProc cb, IntPtr lParam);
  [DllImport("user32.dll")] public static extern bool EnumChildWindows(IntPtr hWnd, EnumProc cb, IntPtr lParam);
  [DllImport("user32.dll")] public static extern int GetWindowText(IntPtr hWnd, StringBuilder text, int max);
  [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr hWnd);
  [DllImport("user32.dll")] public static extern IntPtr SendMessage(IntPtr hWnd, int msg, IntPtr wParam, IntPtr lParam);
  public const int BM_CLICK = 0x00F5;
}
"@

function Find-Dialogs {
  $script:dialogs = @()
  $cb = [TrashClick+EnumProc]{
    param($hWnd, $lParam)
    $sb = New-Object System.Text.StringBuilder 256
    [TrashClick]::GetWindowText($hWnd, $sb, 256) | Out-Null
    if ($sb.ToString() -eq "Move Project to Trash?" -and [TrashClick]::IsWindowVisible($hWnd)) { $script:dialogs += $hWnd }
    return $true
  }
  [TrashClick]::EnumWindows($cb, [IntPtr]::Zero) | Out-Null
  return $script:dialogs
}

function Click-Trash([IntPtr]$dlg) {
  $script:kids = @()
  $ccb = [TrashClick+EnumProc]{
    param($hWnd, $lParam)
    $sb = New-Object System.Text.StringBuilder 256
    [TrashClick]::GetWindowText($hWnd, $sb, 256) | Out-Null
    $script:kids += ,@($hWnd, $sb.ToString())
    return $true
  }
  [TrashClick]::EnumChildWindows($dlg, $ccb, [IntPtr]::Zero) | Out-Null
  foreach ($k in $script:kids) {
    if ($k[1] -match "Trash") {
      [TrashClick]::SendMessage($k[0], [TrashClick]::BM_CLICK, [IntPtr]::Zero, [IntPtr]::Zero) | Out-Null
      return $true
    }
  }
  return $false
}

$deadline = (Get-Date).AddSeconds($WaitSeconds)
while ((Get-Date) -lt $deadline) {
  $dialogs = Find-Dialogs
  if ($dialogs.Count -gt 0) {
    foreach ($d in $dialogs) { Click-Trash $d | Out-Null }
    Start-Sleep -Milliseconds 600
    if ((Find-Dialogs).Count -eq 0) { exit 0 }
  }
  Start-Sleep -Milliseconds 400
}
exit 1