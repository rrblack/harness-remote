# measure-rebuild.ps1: times each stage of Bionic rebuilding its window after the X button,
# to see where the 14-25 s goes. It closes Bionic's window (same as pressing X), then asks
# Bionic to rebuild it exactly the way the desktop icon does, and prints a timeline.
#   pwsh -File measure-rebuild.ps1
param([int]$TimeoutSec = 90)
$exe  = 'C:\Users\Kyle\AppData\Local\Programs\Bionic\Bionic.exe'
$flag = Join-Path $env:USERPROFILE '.harness-remote\show-requested'

Add-Type -TypeDefinition @'
using System; using System.Text; using System.Collections.Generic; using System.Diagnostics; using System.Runtime.InteropServices;
public static class BM {
  delegate bool EnumProc(IntPtr h, IntPtr l);
  [DllImport("user32.dll")] static extern bool EnumWindows(EnumProc cb, IntPtr l);
  [DllImport("user32.dll")] static extern int GetWindowText(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] static extern int GetClassName(IntPtr h, StringBuilder s, int n);
  [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr h);
  [DllImport("user32.dll")] public static extern bool IsWindow(IntPtr h);
  [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
  [DllImport("user32.dll")] public static extern bool PostMessage(IntPtr h, uint m, IntPtr w, IntPtr l);
  // Top-level Chromium windows owned by Bionic, one "hwnd|visible|title" string each.
  public static List<string> Windows() {
    var pids = new HashSet<uint>();
    foreach (var p in Process.GetProcessesByName("Bionic")) { pids.Add((uint)p.Id); p.Dispose(); }
    var r = new List<string>();
    EnumWindows((h, l) => {
      uint pid; GetWindowThreadProcessId(h, out pid);
      if (!pids.Contains(pid)) return true;
      var c = new StringBuilder(256); GetClassName(h, c, 256);
      if (c.ToString() != "Chrome_WidgetWin_1") return true;
      var t = new StringBuilder(256); GetWindowText(h, t, 256);
      r.Add(h.ToInt64().ToString("X") + "|" + IsWindowVisible(h) + "|" + t.ToString());
      return true;
    }, IntPtr.Zero);
    return r;
  }
}
'@

function Get-MainWindow {
  foreach ($w in [BM]::Windows()) {
    $p = $w.Split('|', 3)
    if ($p[2] -eq 'Bionic') { return [IntPtr][Convert]::ToInt64($p[0], 16) }
  }
  return [IntPtr]::Zero
}
function Set-ShowFlag { try { Set-Content -Path $flag -Value ([DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()) -NoNewline } catch { } }

# Runs one JS expression in Bionic's page over CDP (port 9222) and returns the value.
function Invoke-Cdp([string]$wsUrl, [string]$expr) {
  $ws = [System.Net.WebSockets.ClientWebSocket]::new()
  try {
    $ct = [Threading.CancellationToken]::None
    if (-not $ws.ConnectAsync([Uri]$wsUrl, $ct).Wait(3000)) { return $null }
    $msg = @{ id = 1; method = 'Runtime.evaluate'; params = @{ expression = $expr; returnByValue = $true } } | ConvertTo-Json -Compress -Depth 5
    $out = [Text.Encoding]::UTF8.GetBytes($msg)
    [void]$ws.SendAsync([ArraySegment[byte]]::new($out), [System.Net.WebSockets.WebSocketMessageType]::Text, $true, $ct).Wait(3000)
    $buf = New-Object byte[] 65536; $acc = New-Object IO.MemoryStream
    do {
      $r = $ws.ReceiveAsync([ArraySegment[byte]]::new($buf), $ct)
      if (-not $r.Wait(5000)) { return $null }
      $acc.Write($buf, 0, $r.Result.Count)
    } while (-not $r.Result.EndOfMessage)
    $resp = [Text.Encoding]::UTF8.GetString($acc.ToArray()) | ConvertFrom-Json
    return $resp.result.result.value
  } catch { return $null } finally { $ws.Dispose() }
}

if (-not (Get-Process Bionic -ErrorAction SilentlyContinue)) { Write-Host 'Bionic is not running. Start it first, then run this again.'; exit 1 }

$main = Get-MainWindow
if ($main -ne [IntPtr]::Zero) {
  Write-Host "Closing Bionic's window (same as pressing X)..."
  [void][BM]::PostMessage($main, 0x0010, [IntPtr]::Zero, [IntPtr]::Zero)   # WM_CLOSE
  $deadline = (Get-Date).AddSeconds(10)
  while ([BM]::IsWindow($main) -and (Get-Date) -lt $deadline) { Start-Sleep -Milliseconds 100 }
  if ([BM]::IsWindow($main)) { Write-Host 'The window did not close; nothing measured.'; exit 1 }
  Start-Sleep -Seconds 3
} else {
  Write-Host 'Bionic has no window right now (closed with X earlier). Measuring the rebuild.'
}

$before = @{}
foreach ($w in [BM]::Windows()) { $before[$w.Split('|', 3)[0]] = $true }
$gpu = try { (& nvidia-smi --query-gpu=name,memory.used,memory.total --format=csv,noheader 2>$null) -join '; ' } catch { 'n/a' }

Write-Host ''
Write-Host 'Timeline (ms after asking Bionic to rebuild, the way the desktop icon does):'
Set-ShowFlag   # keeps bionic-watch from hiding the new window while we measure
$t0epoch = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
$sw = [Diagnostics.Stopwatch]::StartNew()
$second = Start-Process -FilePath $exe -PassThru
$marks = [ordered]@{}
function Mark([string]$k) {
  if (-not $marks.Contains($k)) { $marks[$k] = [int]$sw.Elapsed.TotalMilliseconds; Write-Host ('{0,8} ms  {1}' -f $marks[$k], $k) }
}

$lastFlag = 0; $lastCdp = -1000; $pageWs = $null; $visibleAt = -1
while ($sw.Elapsed.TotalSeconds -lt $TimeoutSec) {
  $now = [int]$sw.Elapsed.TotalMilliseconds
  if ($now - $lastFlag -ge 1000) { Set-ShowFlag; $lastFlag = $now }
  if ($second.HasExited) { Mark 'second Bionic.exe passed the request on and exited' }
  foreach ($w in [BM]::Windows()) {
    $p = $w.Split('|', 3)
    if ($before.ContainsKey($p[0])) { continue }
    Mark 'new window created by Bionic'
    if ($p[2]) { Mark ('window title became "' + $p[2] + '"') }
    if ($p[1] -eq 'True') { Mark 'window visible'; if ($visibleAt -lt 0) { $visibleAt = $now } }
  }
  if ($now - $lastCdp -ge 250) {
    $lastCdp = $now
    try {
      $targets = Invoke-RestMethod -Uri 'http://127.0.0.1:9222/json/list' -TimeoutSec 1
      $page = $targets | Where-Object { $_.type -eq 'page' -and $_.url -like '*index.html*' } | Select-Object -First 1
      if ($page) { Mark 'renderer page created (CDP)'; $pageWs = $page.webSocketDebuggerUrl }
    } catch { }
  }
  if ($visibleAt -ge 0 -and $now - $visibleAt -gt 4000) { break }
  Start-Sleep -Milliseconds 50
}
try { Remove-Item $flag -ErrorAction SilentlyContinue } catch { }

if ($pageWs) {
  $expr = 'JSON.stringify((function(){var t=performance.timing;var f=performance.getEntriesByName("first-contentful-paint")[0];' +
          'return {nav:t.navigationStart,resp:t.responseEnd,dcl:t.domContentLoadedEventEnd,load:t.loadEventEnd,fcp:f?Math.round(t.navigationStart+f.startTime):0,' +
          'res:performance.getEntriesByType("resource").length};})())'
  $v = Invoke-Cdp $pageWs $expr
  if ($v) {
    $pt = $v | ConvertFrom-Json
    Write-Host ''
    Write-Host 'Inside the page (ms after the rebuild request):'
    if ($pt.nav)  { Write-Host ('{0,8} ms  page started loading' -f ($pt.nav - $t0epoch)) }
    if ($pt.resp) { Write-Host ('{0,8} ms  index.html received' -f ($pt.resp - $t0epoch)) }
    if ($pt.dcl)  { Write-Host ('{0,8} ms  scripts parsed (DOMContentLoaded)' -f ($pt.dcl - $t0epoch)) }
    if ($pt.load) { Write-Host ('{0,8} ms  page fully loaded' -f ($pt.load - $t0epoch)) }
    if ($pt.fcp)  { Write-Host ('{0,8} ms  first paint' -f ($pt.fcp - $t0epoch)) }
    Write-Host ('          ({0} files loaded by the page)' -f $pt.res)
  }
}
Write-Host ''
Write-Host ('GPU: ' + $gpu)
if (-not $marks.Contains('window visible')) { Write-Host ('The window never became visible within {0} s.' -f $TimeoutSec) }
