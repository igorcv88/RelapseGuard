<#
RelapseGuard — harness físico do Windows (E07). PowerShell 5.1+, como Administrador.
Usa só o domínio reservado relapseguard-lab.example (RFC 2606); não toca serviços reais.
Não roda durante sessão real. Não desinstala nem desativa a proteção.
Relatório: %USERPROFILE%\Downloads\RelapseGuard_Windows_Validation.json
#>
param([string]$Agent = "$env:ProgramFiles\RelapseGuard\rg-agent.exe", [switch]$SkipChrome)
$ErrorActionPreference = 'Stop'
$HarnessProtocol = 2
$Domain = 'example.net'
$ControlDomain = 'example.org'
$Hosts = "$env:SystemRoot\System32\drivers\etc\hosts"
$PolicyKey = 'HKLM:\SOFTWARE\Policies\Google\Chrome\URLBlocklist'
$Out = Join-Path $env:USERPROFILE 'Downloads\RelapseGuard_Windows_Validation.json'
$results = New-Object System.Collections.ArrayList
$t0 = Get-Date

function Log($m) { Write-Host ("[rg {0,4}s] {1}" -f [int]((Get-Date) - $t0).TotalSeconds, $m) }
function Rec($id, $verdict, $ms, $detail) {
  [void]$results.Add([ordered]@{ id = $id; verdict = $verdict; ms = $ms; detail = $detail })
  Log "$id $verdict (${ms}ms) $detail"
}
function St { (& $Agent status | Out-String | ConvertFrom-Json) }
function WaitFor([scriptblock]$cond, [int]$seconds) {
  $sw = [Diagnostics.Stopwatch]::StartNew()
  while ($sw.Elapsed.TotalSeconds -lt $seconds) { if (& $cond) { return [int]$sw.ElapsedMilliseconds }; Start-Sleep -Milliseconds 500 }
  return -1
}
function HostsHas { (Get-Content $Hosts) -contains "0.0.0.0 $Domain" }
function PolicyHas { $p = Get-ItemProperty $PolicyKey -ErrorAction SilentlyContinue; if (!$p) { return $false }
  @($p.PSObject.Properties | Where-Object { $_.Name -match '^77\d\d$' -and $_.Value -eq $Domain }).Count -gt 0 }

# ---------- preflight ----------
$admin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
if (!$admin) { Write-Error 'Execute como Administrador.'; exit 2 }
$svc = Get-Service RelapseGuard -ErrorAction SilentlyContinue
if (!$svc -or $svc.Status -ne 'Running') { Write-Error 'Serviço RelapseGuard ausente ou parado.'; exit 2 }
$s = St
if (!$s -or !$s.flow) { Write-Error 'rg-agent status não retornou JSON válido.'; exit 2 }
$info = Join-Path (Split-Path $PSCommandPath) 'build-info.txt'
$expected = if (Test-Path $info) { (Get-Content $info | Where-Object { $_ -like 'agent_sha256=*' }) -replace 'agent_sha256=', '' } else { '' }
$actual = (Get-FileHash $Agent -Algorithm SHA256).Hash.ToLower()
$build = [ordered]@{ harness_protocol = $HarnessProtocol; app_version = $s.app_version; agent_sha256 = $actual; expected_sha256 = $expected;
  build_match = ($expected -eq '' -or $expected -eq $actual); windows = (Get-CimInstance Win32_OperatingSystem).Caption }
if (!$build.build_match) { Write-Error "Binário instalado difere do artefato ($actual)."; exit 3 }
if ($s.flow -eq 'LOCKED' -or ($s.blocked -and @($s.blocked).Count -gt 0)) { Write-Error 'Sessão ou restrição real ativa: nenhum teste mutável.'; exit 4 }
Log "preflight ok: $($s.app_version) $($build.windows)"
$before = $s.counters

# ---------- serviço resiste a operações administrativas comuns ----------
$sw = [Diagnostics.Stopwatch]::StartNew()
try { Stop-Service RelapseGuard -ErrorAction Stop; $stopped = $true } catch { $stopped = $false }
Rec 'W-SVC-STOP' ($(if (!$stopped -and (Get-Service RelapseGuard).Status -eq 'Running') { 'PASS' } else { 'FAIL' })) $sw.ElapsedMilliseconds "stop_denied=$(!$stopped)"
if ($stopped) { Start-Service RelapseGuard }

& sc.exe config RelapseGuard start= disabled | Out-Null
$rc = $LASTEXITCODE
Rec 'W-SVC-CONFIG' ($(if ($rc -ne 0) { 'PASS' } else { 'FAIL' })) 0 "sc_config_exit=$rc"
if ($rc -eq 0) { & sc.exe config RelapseGuard start= auto | Out-Null }

$pid0 = (Get-CimInstance Win32_Service -Filter "Name='RelapseGuard'").ProcessId
try { Stop-Process -Id $pid0 -Force -ErrorAction Stop; $killed = $true } catch { $killed = $false }
if ($killed) {
  $ms = WaitFor { $p = (Get-CimInstance Win32_Service -Filter "Name='RelapseGuard'"); $p.State -eq 'Running' -and $p.ProcessId -ne $pid0 } 40
  Rec 'W-KILL' ($(if ($ms -ge 0) { 'PASS' } else { 'FAIL' })) $ms 'processo morto; reinício por ações de falha'
} else {
  Rec 'W-KILL' 'INCONCLUSIVE' 0 'kill_denied=true (o Windows negou encerrar o processo; reinício não exercitado)'
}
WaitFor { try { St | Out-Null; $true } catch { $false } } 20 | Out-Null

# ---------- sessão de teste sintética (2 min) ----------
& $Agent test $Domain 2 | Out-Null
$ms = WaitFor { (HostsHas) -and (PolicyHas) } 40
Rec 'W-APPLY' ($(if ($ms -ge 0) { 'PASS' } else { 'FAIL' })) $ms "hosts=$(HostsHas) policy=$(PolicyHas)"
$addr = ''
$rdns = ''
for ($i = 0; $i -lt 10; $i++) {
  $addr = try { ([Net.Dns]::GetHostAddresses($Domain) | ForEach-Object { $_.IPAddressToString }) -join ',' } catch { "err:$($_.Exception.InnerException.Message)" }
  $rdns = try { ((Resolve-DnsName -Name $Domain -Type A -ErrorAction Stop | Where-Object { $_.IPAddress }) | ForEach-Object { $_.IPAddress }) -join ',' } catch { "err:$($_.Exception.Message)" }
  if ($addr -match '0\.0\.0\.0' -or $rdns -match '0\.0\.0\.0') { break }
  Start-Sleep -Milliseconds 500
}
$ctrlRdns = try { ((Resolve-DnsName -Name $ControlDomain -Type A -ErrorAction Stop | Where-Object { $_.IPAddress }) | ForEach-Object { $_.IPAddress }) -join ',' } catch { 'err' }
$hostsOk = ($addr -match '0\.0\.0\.0' -or $rdns -match '0\.0\.0\.0') -and ($ctrlRdns -notmatch '0\.0\.0\.0')
Rec 'W-HOSTS-RESOLVE' ($(if ($hostsOk) { 'PASS' } else { 'FAIL' })) 0 "gethost=$addr rdns=$rdns ctrl=$ctrlRdns"

& $Agent uninstall | Out-Null
$rc = $LASTEXITCODE
Rec 'W-UNINSTALL-GATE' ($(if ($rc -ne 0 -and (Get-Service RelapseGuard -ErrorAction SilentlyContinue)) { 'PASS' } else { 'FAIL' })) 0 "uninstall_exit=$rc"

# ---------- adulteração é revertida e registrada (+ W-CHROME-POLICY isolado do hosts) ----------
[IO.File]::WriteAllLines($Hosts, [string[]]((Get-Content $Hosts) | Where-Object { $_ -notmatch [regex]::Escape($Domain) }))
& ipconfig.exe /flushdns | Out-Null
if (!$SkipChrome) {
  $chrome = @("$env:ProgramFiles\Google\Chrome\Application\chrome.exe", "${env:ProgramFiles(x86)}\Google\Chrome\Application\chrome.exe") | Where-Object { Test-Path $_ } | Select-Object -First 1
  if ($chrome) {
    function ChromeDom($url) {
      $tmp = Join-Path $env:TEMP ('rg-chrome-' + [Guid]::NewGuid().ToString('N'))
      try {
        $psi = New-Object System.Diagnostics.ProcessStartInfo($chrome, "--do-not-de-elevate --headless=new --disable-gpu --no-first-run --user-data-dir=`"$tmp`" --dump-dom $url")
        $psi.UseShellExecute = $false; $psi.RedirectStandardOutput = $true; $psi.RedirectStandardError = $true
        $p = [System.Diagnostics.Process]::Start($psi)
        $dom = $p.StandardOutput.ReadToEnd()
        $p.WaitForExit(15000) | Out-Null
        return $dom
      } finally { Remove-Item -Recurse -Force $tmp -ErrorAction SilentlyContinue }
    }
    $ctrlDom = ChromeDom "https://$ControlDomain/"
    if ($ctrlDom -notmatch 'Example Domain') {
      Rec 'W-CHROME-POLICY' 'SKIP' 0 "controle $ControlDomain inacessível (offline?)"
    } else {
      $targetDom = ChromeDom "https://$Domain/"
      $blocked = ($targetDom -notmatch 'Example Domain')
      $v = if ($blocked) { 'PASS' } else { 'FAIL' }
      Rec 'W-CHROME-POLICY' $v 0 "policy_only_blocked=$blocked target_dom_len=$($targetDom.Length) ctrl_ok=True hosts_present=$(HostsHas)"
    }
  } else { Rec 'W-CHROME-POLICY' 'SKIP' 0 'chrome ausente' }
}
$ms = WaitFor { HostsHas } 45
$c = (St).counters
Rec 'W-TAMPER-HOSTS' ($(if ($ms -ge 0 -and $c.tamper_hosts -gt $before.tamper_hosts) { 'PASS' } else { 'FAIL' })) $ms "tamper_hosts=$($c.tamper_hosts)"

$p = Get-ItemProperty $PolicyKey
$name = ($p.PSObject.Properties | Where-Object { $_.Name -match '^77\d\d$' -and $_.Value -eq $Domain } | Select-Object -First 1).Name
Remove-ItemProperty $PolicyKey -Name $name
$ms = WaitFor { PolicyHas } 45
$c = (St).counters
Rec 'W-TAMPER-POLICY' ($(if ($ms -ge 0 -and $c.tamper_chrome_policy -gt $before.tamper_chrome_policy) { 'PASS' } else { 'FAIL' })) $ms "tamper_chrome_policy=$($c.tamper_chrome_policy)"

# ---------- expiração restaura ----------
Log 'aguardando a expiração do teste (até 3 min)'
$ms = WaitFor { !(HostsHas) -and !(PolicyHas) -and ((St).flow -eq 'READY') } 200
Rec 'W-RESTORE' ($(if ($ms -ge 0) { 'PASS' } else { 'FAIL' })) $ms "hosts=$(HostsHas) policy=$(PolicyHas)"

$e = (St).coverage.extension
Rec 'W-EXTENSION' ($(if ($e -eq 'connected') { 'PASS' } else { 'SKIP' })) 0 "extension=$e (abra o Chrome com a extensão para avaliar)"

$doc = [ordered]@{ harness_protocol = $HarnessProtocol; build = $build; finished = (Get-Date).ToUniversalTime().ToString('o'); results = $results }
$doc | ConvertTo-Json -Depth 6 | Set-Content $Out -Encoding UTF8
$sum = $results | Group-Object { $_.verdict } | ForEach-Object { "$($_.Name)=$($_.Count)" }
Log "concluído: $($sum -join ' ') -> $Out"
