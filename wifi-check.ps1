# wifi-check.ps1 - READ ONLY. Changes nothing on your computer or router.
# Output is also saved to your Desktop as wifi-report.txt
$out = Join-Path ([Environment]::GetFolderPath('Desktop')) 'wifi-report.txt'
Start-Transcript -Path $out -Force | Out-Null
$ErrorActionPreference = 'SilentlyContinue'

function H($t){ Write-Host ""; Write-Host "===== $t =====" -ForegroundColor Cyan }

H "STEP 1a: PING + JITTER (to 1.1.1.1, 20 pings)"
$p = Test-Connection 1.1.1.1 -Count 20
$t = $p | ForEach-Object { if ($_.ResponseTime -ne $null) { $_.ResponseTime } else { $_.Latency } }
$t = @($t | Where-Object { $_ -ne $null })
if ($t.Count -gt 1) {
  $d = for($i=1;$i -lt $t.Count;$i++){ [math]::Abs($t[$i]-$t[$i-1]) }
  "Ping avg (ms): {0:N1}   min: {1}   max: {2}" -f ($t | Measure-Object -Average).Average, ($t | Measure-Object -Minimum).Minimum, ($t | Measure-Object -Maximum).Maximum
  "Jitter (ms):   {0:N1}" -f ($d | Measure-Object -Average).Average
  "Lost pings:    {0} of 20" -f (20 - $t.Count)
} else { "Ping failed" }

H "STEP 1b: DOWNLOAD SPEED (4 parallel streams x 50MB from Cloudflare)"
try {
  Add-Type -AssemblyName System.Net.Http
  $c = New-Object System.Net.Http.HttpClient
  $c.Timeout = [TimeSpan]::FromSeconds(60)
  $sw = [Diagnostics.Stopwatch]::StartNew()
  $tasks = 1..4 | ForEach-Object { $c.GetByteArrayAsync("https://speed.cloudflare.com/__down?bytes=50000000") }
  [void][System.Threading.Tasks.Task]::WaitAll($tasks)
  $sw.Stop()
  $bytes = ($tasks | ForEach-Object { $_.Result.Length } | Measure-Object -Sum).Sum
  $mbps = ($bytes * 8 / 1e6) / $sw.Elapsed.TotalSeconds
  "Download: {0:N0} Mbps  ({1:N1}% of 1000 Mbps plan)  in {2:N1}s" -f $mbps, ($mbps/10), $sw.Elapsed.TotalSeconds
} catch { "Download test failed: $($_.Exception.Message)" }

H "STEP 2a: CONNECTED WI-FI (band, signal, channel)"
netsh wlan show interfaces

H "STEP 2b: DNS SERVERS"
Get-DnsClientServerAddress -AddressFamily IPv4 | Where-Object { $_.ServerAddresses } | Format-Table InterfaceAlias, ServerAddresses -AutoSize

H "STEP 2c: VPN"
$v = Get-VpnConnection
if ($v) { $v | Format-Table Name, ServerAddress, ConnectionStatus -AutoSize } else { "No built-in Windows VPN configured" }
"Adapters that look like VPN/tunnel and are Up:"
Get-NetAdapter | Where-Object { $_.Status -eq 'Up' -and $_.InterfaceDescription -match 'VPN|TAP|Wintun|WireGuard|Tailscale|ZeroTier|Fortinet|Cisco|OpenVPN|Nord|Proton|Express' } | Format-Table Name, InterfaceDescription -AutoSize

H "STEP 2d: POWER SAVING"
"Active power plan:"; powercfg /getactivescheme
"Wi-Fi adapter may be turned off to save power?"
Get-NetAdapterPowerManagement | Format-Table Name, AllowComputerToTurnOffDevice, WakeOnMagicPacket -AutoSize

H "STEP 2e: APPS WITH OPEN INTERNET CONNECTIONS NOW (connection count, NOT bandwidth)"
Get-NetTCPConnection -State Established | Where-Object { $_.RemoteAddress -notmatch '^(127\.|::1|10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)' } |
  Group-Object OwningProcess | ForEach-Object {
    $pr = Get-Process -Id $_.Name
    [pscustomobject]@{ App = $pr.ProcessName; Connections = $_.Count; Example = ($_.Group | Select-Object -First 1).RemoteAddress }
  } | Sort-Object Connections -Descending | Select-Object -First 15 | Format-Table -AutoSize

H "STEP 4: DEVICES ON MY NETWORK (IP + MAC; I will identify the makers)"
Get-NetNeighbor -AddressFamily IPv4 | Where-Object { $_.State -in 'Reachable','Stale','Delay','Probe' -and $_.IPAddress -notmatch '^(224|239|255)\.' -and $_.LinkLayerAddress } | Sort-Object IPAddress | Format-Table IPAddress, LinkLayerAddress, State -AutoSize

H "STEP 5: NEARBY WI-FI NETWORKS (channel, signal, band)"
netsh wlan show networks mode=bssid

Write-Host ""
Write-Host "DONE. Report saved to: $out" -ForegroundColor Green
Stop-Transcript | Out-Null
