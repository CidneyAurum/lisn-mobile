param(
    [string]$Output = (Join-Path $PSScriptRoot '..\..\qa-local\plugins'),
    [switch]$Offline
)
$ErrorActionPreference = 'Stop'
$assets = Join-Path $PSScriptRoot '..\app\src\main\assets'
$mf = Get-Content -LiteralPath (Join-Path $assets 'musicfree-subscription.json') -Encoding UTF8 -Raw | ConvertFrom-Json
$lx = Get-Content -LiteralPath (Join-Path $assets 'lx-catalog.json') -Encoding UTF8 -Raw | ConvertFrom-Json
if (-not $mf.plugins -or -not $lx) { throw 'Empty plugin manifest' }
$null = New-Item -ItemType Directory -Force -Path $Output
$directory = (Resolve-Path -LiteralPath $Output).Path
$verified = 0
foreach ($plugin in @($mf.plugins) + @($lx)) {
    if ($plugin.id -notmatch '^(sub|pack|extra)-[a-z0-9-]+$' -or $plugin.sha256 -notmatch '^[0-9a-f]{64}$') {
        throw 'Invalid fixture entry'
    }
    if ($plugin.id -like 'pack-*') {
        $repository = $plugin.repo
        $revision = $plugin.revision
        $family = if ($plugin.id -eq 'pack-xinghai') { 'xh' } else { 'lx' }
        $name = 'bundle-' + $family + '-' + $plugin.id.Substring(5) + '.js.src'
    } else {
        $repository = $mf.repo
        $revision = $mf.revision
        $name = 'bundle-hub-' + ((Split-Path $plugin.file -Leaf) -replace '-source\.plugin\.js$','') + '.js.src'
    }
    if ($revision -notmatch '^[0-9a-f]{40}$' -or
        $repository -notin @('hebijunge/musicfree-plugins','pdone/lx-music-source','cdyUuu/lx-music-xinghai-source') -or
        $plugin.file -notmatch '^(?:[a-z0-9-]+/)?[a-z0-9.-]+\.js$' -or $plugin.file.Contains('..') -or
        $name -notmatch '^bundle-[a-z0-9-]+\.js\.src$') { throw 'Invalid source or fixture name' }
    $target = Join-Path $directory $name
    if (-not (Test-Path -LiteralPath $target)) {
        if ($Offline) { throw "Missing fixture: $name" }
        $temporary = Join-Path $directory ([guid]::NewGuid().ToString('N') + '.part')
        try {
            $url = "https://raw.githubusercontent.com/$repository/$revision/$($plugin.file)"
            & curl.exe -q -fsS --proto '=https' --connect-timeout 10 --max-time 40 --max-filesize 2097152 --retry 2 -o $temporary $url
            if ($LASTEXITCODE -ne 0 -or (Get-FileHash -LiteralPath $temporary).Hash -ne $plugin.sha256) {
                throw "Download or hash check failed: $name"
            }
            Move-Item -LiteralPath $temporary -Destination $target -ErrorAction Stop
        } finally {
            if (Test-Path -LiteralPath $temporary) { Remove-Item -LiteralPath $temporary -Force }
        }
    }
    if ((Get-FileHash -LiteralPath $target).Hash -ne $plugin.sha256) {
        throw "Wrong cached version: $name. Provide an empty output directory to download a fresh copy."
    }
    $verified++
}
Write-Output "PASS verified $verified scripts in $directory"
