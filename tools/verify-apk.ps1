param(
    [string]$Apk = (Join-Path $PSScriptRoot '..\app\build\outputs\apk\release\app-release.apk'),
    [string]$Previous,
    [string]$BuildTools
)
$ErrorActionPreference = 'Stop'
if (-not $BuildTools) {
    $sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }
    $BuildTools = (Get-ChildItem -LiteralPath (Join-Path $sdk 'build-tools') -Directory |
        Where-Object { $_.Name -match '^\d+\.\d+\.\d+$' } |
        Sort-Object { [version]$_.Name } -Descending | Select-Object -First 1).FullName
}
function Get-LisnApkReport([string]$Path) {
    $sign = & (Join-Path $BuildTools 'apksigner.bat') verify --verbose --print-certs $Path
    if ($LASTEXITCODE -ne 0) { throw "Signature check failed ($Path)" }
    $digest = ($sign | Where-Object { $_ -match '^Signer #1 certificate SHA-256 digest:' } | Select-Object -First 1) -replace '^.*digest: ', ''
    if ($digest.Length -ne 64) { throw 'Signer not found' }
    $badging = & (Join-Path $BuildTools 'aapt.exe') dump badging $Path
    if ($LASTEXITCODE -ne 0) { throw 'aapt failed' }
    $pkg = $badging | Where-Object { $_ -match '^package:' } | Select-Object -First 1
    if ($pkg -notmatch "name='com\.glass\.lisn' versionCode='(\d+)' versionName='([^']+)'") { throw "Unexpected package name ($Path)" }
    $code = [int]$Matches[1]
    $version = $Matches[2]
    if ($badging -match '^application-debuggable') { throw 'Debuggable package' }
    $v2 = [bool]($sign -match 'Verified using v2 scheme .*true')
    [pscustomobject]@{ version=$version; code=$code; signer=$digest; v2=$v2;
        sha256=(Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash }
}
$current = Get-LisnApkReport $Apk
if (-not $current.v2) { throw 'v2 signature expected' }
if ($Previous) {
    $before = Get-LisnApkReport $Previous
    if ($current.signer -ne $before.signer -or $current.code -le $before.code) { throw 'Incompatible signature or version code' }
    Write-Output "PASS signer and version code: $($before.version) -> $($current.version)"
}
Write-Output "PASS com.glass.lisn $($current.version) ($($current.code)), APK v2"
Write-Output $current.sha256
