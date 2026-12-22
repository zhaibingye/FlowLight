#Requires -Version 7.4
# Test fixture only. Requires an isolated API 24 or 34 emulator running the benchmark receiver on its home page.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidatePattern('^emulator-[0-9]+$')][string]$Serial,
    [ValidateRange(15, 86400)][int]$Seconds = 600,
    [switch]$PreferHevc
)

$ErrorActionPreference = 'Stop'
$sdk = & "$PSScriptRoot/Get-AndroidSdk.ps1"
$adb = Join-Path $sdk 'platform-tools/adb.exe'
$java = if ($env:JAVA_HOME -and (Test-Path "$env:JAVA_HOME/bin/java.exe")) {
    Join-Path $env:JAVA_HOME 'bin/java.exe'
} else { (Get-Command java.exe -CommandType Application | Select-Object -First 1).Source }
$package = 'io.github.zhaibingye.flowlight.receiver'
$root = (Resolve-Path "$PSScriptRoot/../build/portable/FlowLight").Path
$cp = (Get-Content -Raw -Encoding utf8 "$PSScriptRoot/../build/windows/probe-classpath.txt").Trim() + ";$root\bin\app\*"

function Get-ReceiverSample([string]$Label) {
    $processId = & $adb -s $Serial shell pidof $package
    if (!$processId) { throw 'Receiver exited' }
    $memory = & $adb -s $Serial shell dumpsys meminfo $package |
        Select-String '^\s*TOTAL(?:\s+PSS:)?\s+(\d+)' | Select-Object -First 1
    $threads = (& $adb -s $Serial shell "cat /proc/$processId/status | grep Threads") -replace '\D',''
    $layer = "SurfaceView - $package/$package.MainActivity"
    if ($api -eq '34') {
        $layer = & $adb -s $Serial shell dumpsys SurfaceFlinger --list |
            Where-Object { $_ -like "*$package*" -and $_ -match '^SurfaceView[\w./#() \[\]-]+\(BLAST\)[\w ./#()-]*$' } |
            Select-Object -First 1
    }
    $timing = if ($layer) { & $adb -s $Serial shell "dumpsys SurfaceFlinger --latency '$layer'" }
    $frames = @($timing | Where-Object { $_ -match '^[1-9]\d+\s+[1-9]\d+\s+[1-9]\d+' })
    $pts = ($frames | ForEach-Object { ($_ -split '\s+')[0] -as [long] } | Measure-Object -Maximum).Maximum
    $pss = $memory.Matches.Groups[1].Value
    "$Label pid=$processId pssKiB=$pss threads=$threads frames=$($frames.Count) pts=$pts"
}

function Send-EmulatorPin([Diagnostics.Process]$Probe) {
    $raw = (& $adb -s $Serial exec-out uiautomator dump /dev/tty 2>$null) -join ''
    if (!$raw.Contains('</hierarchy>')) { throw 'No receiver UI' }
    [xml]$xml = $raw.Substring($raw.IndexOf('<?xml'), $raw.IndexOf('</hierarchy>') + 12 - $raw.IndexOf('<?xml'))
    $code = @($xml.SelectNodes('//node') | Where-Object { $_.package -eq $package -and $_.text -match '^\d{3} +\d{3}$' })
    if ($code.Count -ne 1) { throw 'Expected a single pairing screen' }
    $Probe.StandardInput.WriteLine($code[0].text.Replace(' ', ''))
    $Probe.StandardInput.Flush()
}

$api = & $adb -s $Serial shell getprop ro.build.version.sdk
if ((& $adb -s $Serial shell getprop ro.kernel.qemu) -ne '1' -or
    $api -notin @('24','34') -or
    !(& $adb -s $Serial shell dumpsys package $package | Select-String 'versionName=\S+-test$')) {
    throw 'Expected an isolated API 24 or 34 emulator with the benchmark APK'
}
$info = [Diagnostics.ProcessStartInfo]::new($java)
$info.CreateNoWindow = $true
$info.UseShellExecute = $false
$info.RedirectStandardInput = $true
$info.RedirectStandardOutput = $true
$info.Environment['TEMP'] = $info.Environment['TMP'] = "$root\data\temp"
$mode = if ($PreferHevc) { '--soak-hevc' } else { '--soak' }
foreach ($arg in @('--enable-native-access=ALL-UNNAMED', '-XX:-UsePerfData', "-Duser.home=$root\data", "-Djava.io.tmpdir=$root\data\temp",
        '-Dfile.encoding=UTF-8', '-cp', $cp, 'io.github.zhaibingye.flowlight.desktop.AndroidProbeKt',
        $root, $mode, "$Seconds")) { $info.ArgumentList.Add($arg) }

& $adb -s $Serial forward --no-rebind tcp:54682 tcp:54682 | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Cannot reserve local test port' }
$probe = $null
try {
    Get-ReceiverSample 'idle'
    $probe = [Diagnostics.Process]::Start($info)
    while ($true) {
        $line = $probe.StandardOutput.ReadLineAsync()
        if (!$line.Wait(60000)) { throw 'No sample or progress in 60 seconds' }
        $message = $line.Result
        if ($null -eq $message) { break }
        if ($message -eq 'PIN') {
            Start-Sleep -Milliseconds 400
            Send-EmulatorPin $probe
        } elseif ($message -match '^SAMPLE \d+$') {
            Get-ReceiverSample $message
        } else { $message }
    }
    if (!$probe.WaitForExit(6000) -or $probe.ExitCode -ne 0) { throw 'Streaming probe failed' }
    Start-Sleep -Seconds 60
    Get-ReceiverSample 'stop+60s'
} finally {
    if ($probe) {
        if (!$probe.HasExited) { $probe.Kill() }
        $probe.Dispose()
    }
    & $adb -s $Serial forward --remove tcp:54682 | Out-Null
}
