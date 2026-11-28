# Mide el consumo de CPU de AInoise en un telÃ©fono conectado por adb mientras suena.
# Solo lee: no instala, no pulsa nada, no cambia ajustes del telÃ©fono.
#
#   .\tools\measure-device.ps1 -Serial <device-serial> -Seconds 60
param(
    [Parameter(Mandatory = $true)][string]$Serial,
    [int]$Seconds = 60,
    [string]$Package = 'com.ainoise.app'
)

$adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
function Invoke-Adb { & $adb -s $Serial shell @args }

$appPid = "$(Invoke-Adb pidof $Package)".Trim()
if (-not $appPid) { Write-Output "La app no estÃ¡ en ejecuciÃ³n."; exit 1 }

# Estado: Â¿suena?, Â¿micrÃ³fono abierto?, Â¿pantalla encendida?
$audio = Invoke-Adb dumpsys audio
$playing = [bool]($audio | Select-String "u/pid:\d+/$appPid .*state:started")
$lastRec = $audio | Select-String "rec \w+ riid.*pack:$Package" | Select-Object -Last 1
$recording = [bool]$lastRec -and ($lastRec.Line -notmatch 'rec stop')
$wake = "$(Invoke-Adb dumpsys power | Select-String 'mWakefulness=')".Trim()
$battery = Invoke-Adb dumpsys battery | Select-String 'level|AC powered|USB powered'
Write-Output "pid=$appPid  sonando=$playing  micro=$recording  $wake"
Write-Output ($battery | ForEach-Object { $_.Line.Trim() })

# Tiempo de CPU del proceso y de cada hilo (utime+stime en ticks de 10 ms), antes y despuÃ©s.
$snap = "for t in /proc/$appPid/task/*; do echo `$(cat `$t/comm 2>/dev/null | tr ' ' '_') `$(cut -d')' -f2- `$t/stat 2>/dev/null | cut -d' ' -f13,14); done"
function Read-Threads {
    $map = @{}
    foreach ($line in (Invoke-Adb $snap)) {
        $p = "$line".Trim() -split '\s+'
        if ($p.Count -ge 3) { $map[$p[0]] = [long]$map[$p[0]] + [long]$p[1] + [long]$p[2] }
    }
    $map
}

$before = Read-Threads
$sw = [System.Diagnostics.Stopwatch]::StartNew()
Start-Sleep -Seconds $Seconds
$after = Read-Threads
$elapsed = $sw.Elapsed.TotalSeconds

$rows = foreach ($k in $after.Keys) {
    $ticks = $after[$k] - [long]$before[$k]
    if ($ticks -gt 0) {
        [pscustomobject]@{ Hilo = $k; 'ms CPU' = $ticks * 10; '% de un nucleo' = [math]::Round($ticks * 10 / ($elapsed * 10), 2) }
    }
}
$total = ($rows | Measure-Object -Property 'ms CPU' -Sum).Sum
Write-Output ("Ventana: {0:N0} s. CPU total del proceso: {1} ms = {2:N2} % de un nucleo" -f $elapsed, $total, ($total / ($elapsed * 10)))
$rows | Sort-Object 'ms CPU' -Descending | Select-Object -First 12 | Format-Table -AutoSize
