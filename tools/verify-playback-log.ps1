param(
    [Parameter(Mandatory)][string]$Log,
    [ValidateRange(0,86400)][int]$Seconds = 0,
    [switch]$Signal,
    [switch]$Plugins
)
$ErrorActionPreference = 'Stop'
$lines = @(Get-Content -LiteralPath $Log -Encoding UTF8)
function Get-LisnMatch([string]$Pattern) {
    $rows = @($lines -match $Pattern)
    if ($rows.Count -ne 1) { throw "Expected exactly one record for $Pattern. Found $($rows.Count)." }
    return [regex]::Match($rows[0], $Pattern)
}
$null = Get-LisnMatch '^OK \(1 test\)'
$null = Get-LisnMatch 'run finished: 1 tests, 0 failed, 0 ignored'
if ($lines -match 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|Process crashed|FATAL EXCEPTION') {
    throw 'Test process reported an error.'
}
foreach ($item in 'cold-local-mp3','local-flac','warm-mp3','local-probe-fallback','http-failover','locked','retry',
    'quality-paused','quality-resume','queue-600','pending-cancelled','resume-pending','system-stop','rapid-20',
    'system-pause','system-resume','focus-lost','focus-return','focus-lost-again','focus-manual-resume','clear') {
    $null = Get-LisnMatch ("LisnQA\s*: " + $item + " elapsed=")
}
$times = @()
$outputTimes = @()
for ($i = 0; $i -lt 20; $i++) {
    $null = Get-LisnMatch ("LisnQA\s*: burst-" + $i + ' elapsed=')
    $row = Get-LisnMatch ("LisnQA\s*: start-" + $i + ' controller=(\d+) advancing=(\d+)')
    $times += [int]$row.Groups[1].Value
    $outputTimes += [int]$row.Groups[2].Value
}
foreach ($group in 'burst20','http20','output20') {
    $suffix = if ($group -eq 'http20') { '' } else { ' stops=0' }
    $row = Get-LisnMatch ("LisnQA\s*: " + $group + ' p50=(\d+) p95=(\d+) max=(\d+)' + $suffix + '\s*$')
    $p50 = [int]$row.Groups[1].Value
    $p95 = [int]$row.Groups[2].Value
    $max = [int]$row.Groups[3].Value
    if ($p95 -ge 5000 -or $p50 -gt $p95 -or $max -lt $p95) { throw "Invalid timing: $group" }
    if ($group -ne 'burst20') {
        $sorted = if ($group -eq 'http20') { $times | Sort-Object } else { $outputTimes | Sort-Object }
        if ($p50 -ne $sorted[9] -or $p95 -ne $sorted[18] -or $max -ne $sorted[19]) {
            throw "Timing summary does not match individual samples: $group"
        }
    }
    Write-Output "PASS $group p50=$p50 p95=$p95 max=$max"
}
if ($Signal) {
    foreach ($frequency in 440,660) {
        $row = Get-LisnMatch ("pcm expected=" + $frequency + ' hz=([\d.Ee+-]+) rms=([\d.Ee+-]+) frames=(\d+)')
        $hz = [double]$row.Groups[1].Value
        $rms = [double]$row.Groups[2].Value
        if ([Math]::Abs($hz - $frequency) -gt 10 -or $rms -le 0.0002 -or [int]$row.Groups[3].Value -lt 1) {
            throw "Invalid PCM sample for $frequency Hz."
        }
    }
    $null = Get-LisnMatch 'lease-refreshed elapsed='
    $null = Get-LisnMatch 'lease rejectedReads=[1-9]\d* lookups=2'
    $stable = Get-LisnMatch 'lease-stable elapsed=\d+ position=(\d+)'
    # Count only the recovery, not a new play after the 186 s item rolls over.
    $end = [array]::IndexOf($lines,($lines -match 'lease-stable elapsed=')[0])
    if ($end -lt 1 -or @($lines[0..$end] -match 'request=/lookup/good/lease ').Count -ne 2) {
        throw 'Unexpected lease lookup count before recovery completed.'
    }
    if ([int]$stable.Groups[1].Value -lt 175300) { throw 'Recovery stopped too early.' }
    Write-Output 'PASS PCM 440 / 660 Hz and HTTP lease recovery'
}
if ($Plugins -or ($lines -match 'plugin-audio id=')) {
    $null = Get-LisnMatch 'timers cancel=ok pending=ok repeat=ok'
    $assets = Join-Path $PSScriptRoot '..\app\src\main\assets'
    $mf = Get-Content (Join-Path $assets 'musicfree-subscription.json') -Raw -Encoding UTF8 | ConvertFrom-Json
    $lx = Get-Content (Join-Path $assets 'lx-catalog.json') -Raw -Encoding UTF8 | ConvertFrom-Json
    if (-not $lx -or -not $mf.plugins) { throw 'Missing source manifests.' }
    foreach ($row in @($mf.plugins) + @($lx)) {
        $id = [regex]::Escape($row.id)
        $null = Get-LisnMatch ("subscription id=$id " + '(?:version=\S+ )?registered=true')
        if ($row.id -notlike 'pack-*') { continue }
        $null = Get-LisnMatch "plugin-audio id=$id decoded=true"
        if ($Signal) {
            $pcm = Get-LisnMatch ("plugin-qa-$id " + 'expected=440 hz=([\d.Ee+-]+) rms=([\d.Ee+-]+) frames=(\d+)')
            if ([Math]::Abs([double]$pcm.Groups[1].Value - 440) -gt 10 -or [double]$pcm.Groups[2].Value -le 0.0002 -or [int]$pcm.Groups[3].Value -lt 1) {
                throw "Invalid test signal for $id"
            }
        }
    }
    Write-Output "PASS $($mf.plugins.Count) MusicFree registrations and $($lx.Count) LX fixtures"
}
if ($Seconds -gt 0) {
    $null = Get-LisnMatch 'screen-off-pause elapsed='
    $null = Get-LisnMatch 'screen-off-resume elapsed='
    $row = Get-LisnMatch 'soak-complete checks=(\d+) underruns=(\d+) elapsed=(\d+)'
    if ([int]$row.Groups[1].Value -lt 1 -or [long]$row.Groups[3].Value -lt 1000L * $Seconds) {
        throw 'Soak test incomplete.'
    }
    Write-Output ("PASS " + $row.Value)
}
