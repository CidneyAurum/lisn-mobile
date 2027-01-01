param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-[0-9]+$')][string]$Serial,
    [ValidateRange(0,86400)][int]$Seconds = 0,
    [ValidatePattern('^[0-9]{8}-[0-9]{6}-[0-9]{3}$')][string]$Collect,
    [switch]$Detach, [switch]$Signal,
    [string]$PluginFolder,
    [string]$ToneFolder = (Join-Path $PSScriptRoot '..\..\qa-local\tones'),
    [string]$LogFolder = (Join-Path $PSScriptRoot '..\..\qa-local\logs')
)
$ErrorActionPreference = 'Stop'
$project = Split-Path $PSScriptRoot
function Invoke-LisnAdb([string[]]$Parameters) {
    $out = & adb.exe -s $Serial @Parameters
    if ($LASTEXITCODE -ne 0) { throw "adb exited $LASTEXITCODE for $($Parameters[0])" }
    return $out
}
$name = (Invoke-LisnAdb @('emu','avd','name') | Select-Object -First 1).Trim()
if ($name -notmatch '^LisnQA(35|UI)$') { throw 'This task is restricted to a dedicated LisnQA35 or LisnQAUI emulator.' }
if ((Invoke-LisnAdb @('shell','getprop','sys.boot_completed')) -ne '1') { throw 'Emulator has not finished booting.' }
$null = New-Item -ItemType Directory -Force -Path $LogFolder
$run = if ($Collect) { $Collect } else { Get-Date -Format 'yyyyMMdd-HHmmss-fff' }
$log = Join-Path $LogFolder ("device-$run.log")
$remote = "/data/local/tmp/lisn-qa-$run"
function Receive-LisnDeviceResult {
    $duration = (Invoke-LisnAdb @('shell','cat',"$remote/seconds") | Select-Object -First 1).Trim()
    if ($duration -notmatch '^\d{1,5}$' -or [int]$duration -gt 86400) { throw 'Invalid duration on device.' }
    $until = (Get-Date).AddSeconds([int]$duration + 360)
    while ($true) {
        $status = Invoke-LisnAdb @('shell',"if [ -f $remote/result ]; then cat $remote/result; else echo pending; fi")
        if ($status -ne 'pending') { break }
        if ((Get-Date) -ge $until) { throw "Timeout. Collect later with -Serial $Serial -Collect $run" }
        Start-Sleep -Seconds $(if ([int]$duration -gt 120) { 15 } else { 2 })
    }
    $output = Invoke-LisnAdb @('shell','cat',"$remote/runner.log")
    $events = Invoke-LisnAdb @('shell','cat',"$remote/events.log")
    @($output; $events) | Set-Content -LiteralPath $log -Encoding UTF8
    $withSignal = Invoke-LisnAdb @('shell',"if [ -f $remote/signal ]; then cat $remote/signal; else echo 0; fi")
    $withPlugins = Invoke-LisnAdb @('shell',"if [ -f $remote/plugins ]; then cat $remote/plugins; else echo 0; fi")
    if ($status -ne '0') { throw "Device test exited $status. See $log" }
    & (Join-Path $PSScriptRoot 'verify-playback-log.ps1') -Log $log -Seconds ([int]$duration) -Signal:($withSignal -eq '1') -Plugins:($withPlugins -eq '1')
    Write-Output "PASS $log"
}
if ($Collect) {
    if ($Detach) { throw 'Use either -Collect or -Detach.' }
    Receive-LisnDeviceResult
    return
}
if ((Invoke-LisnAdb @('shell','dumpsys','activity','processes')) -match 'ActiveInstrumentation.*com\.glass\.lisn\.test/') {
    throw 'A LISN device test is already running. Use -Collect with the existing run ID.'
}
Invoke-LisnAdb @('shell','cmd','connectivity','airplane-mode','enable')
Invoke-LisnAdb @('shell','svc','wifi','disable')
$airplane = Invoke-LisnAdb @('shell','settings','get','global','airplane_mode_on')
$wifi = Invoke-LisnAdb @('shell','cmd','wifi','status')
if ($airplane -ne '1' -or -not ($wifi -match 'Wifi is disabled')) { throw 'Test emulator must be offline.' }
Invoke-LisnAdb @('install','-r','-t',(Join-Path $project 'app\build\outputs\apk\debug\app-debug.apk'))
Invoke-LisnAdb @('install','-r','-t',(Join-Path $project 'app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk'))
Invoke-LisnAdb @('shell','pm','grant','com.glass.lisn','android.permission.POST_NOTIFICATIONS')
Invoke-LisnAdb @('shell','pm','grant','com.glass.lisn','android.permission.READ_MEDIA_AUDIO')
Invoke-LisnAdb @('shell','mkdir','-p','/sdcard/Music/LISN')
foreach ($file in @('LISN - Tone 186.mp3','LISN - Tone 40.flac','LISN - Tone 6.mp3')) {
    $testFile = Join-Path $ToneFolder $file
    Invoke-LisnAdb @('push',$testFile,('/sdcard/Music/LISN/' + $file))
    Invoke-LisnAdb @('shell',("content call --uri content://media --method scan_file --arg '/storage/emulated/0/Music/LISN/" + $file + "'"))
}
Invoke-LisnAdb @('shell','input','keyevent','224')
Invoke-LisnAdb @('shell','wm','dismiss-keyguard')
Invoke-LisnAdb @('shell','mkdir','-m','700',$remote)
$plugins = 0
if ($PluginFolder) {
    $roster = Get-Content -LiteralPath (Join-Path $project 'app/src/main/assets/musicfree-subscription.json') -Encoding UTF8 -Raw | ConvertFrom-Json
    $target = 'cache/lisn-qa'
    Invoke-LisnAdb @('shell','run-as','com.glass.lisn','mkdir','-p',$target)
    $lx = Get-Content -LiteralPath (Join-Path $project 'app/src/main/assets/lx-catalog.json') -Encoding UTF8 -Raw | ConvertFrom-Json
    foreach ($plugin in @($roster.plugins) + @($lx)) {
        if ($plugin.id -like 'pack-*') {
            $family = if ($plugin.id -eq 'pack-xinghai') { 'xh' } else { 'lx' }
            $file = Join-Path $PluginFolder ('bundle-' + $family + '-' + $plugin.id.Substring(5) + '.js.src')
        } else {
            $file = Join-Path $PluginFolder ('bundle-hub-' + ((Split-Path $plugin.file -Leaf) -replace '-source\.plugin\.js$','') + '.js.src')
        }
        if ($plugin.id -notmatch '^(sub|pack|extra)-[a-z0-9-]+$' -or (Get-FileHash $file).Hash -ne $plugin.sha256) { throw 'Unverified fixture' }
        Invoke-LisnAdb @('push',$file,"$remote/$($plugin.id).js")
        Invoke-LisnAdb @('shell',"cat $remote/$($plugin.id).js | run-as com.glass.lisn tee $target/$($plugin.id).js >/dev/null")
    }
    $plugins = 1
}
$runner = Join-Path $PSScriptRoot 'run-device-test.sh'
$local = Join-Path $LogFolder "runner-$run.sh"
$body = [IO.File]::ReadAllText($runner).Replace([string][char]13,'')
[IO.File]::WriteAllText([IO.Path]::GetFullPath($local),$body,[Text.UTF8Encoding]::new($false))
Invoke-LisnAdb @('push',$local,"$remote/run.sh")
$sample = [int]$Signal.IsPresent
Invoke-LisnAdb @('shell',"nohup sh $remote/run.sh $Seconds $sample $plugins < /dev/null > $remote/shell.log 2>&1 &")
Write-Output "Run $run on $Serial. Resume with -Serial $Serial -Collect $run"
Start-Sleep -Seconds 2
if ((Invoke-LisnAdb @('shell',"if [ -s $remote/runner.pid ]; then echo ready; else echo failed; fi")) -ne 'ready') {
    throw "Could not start device test. See $remote/shell.log on $Serial"
}
if (-not $Detach) { Receive-LisnDeviceResult }
