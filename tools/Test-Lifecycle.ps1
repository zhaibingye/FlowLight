#Requires -Version 7.4
# Synthetic Windows sender and JVM receiver in one process. Uses no device or desktop input.
[CmdletBinding()]
param(
    [ValidateRange(1,500)][int]$Rounds=6,
    [ValidateRange(0,86400)][int]$PlaySeconds=30,
    [ValidateRange(0,3600)][int]$HoldSeconds=16
)
$ErrorActionPreference='Stop'
$root=(Resolve-Path -LiteralPath "$PSScriptRoot/..").Path
$classes=(Get-Content -Raw -LiteralPath "$root/build/windows/probe-classpath.txt").Trim()
$app="$root/build/portable/FlowLight"
if (!(Test-Path -LiteralPath "$app/flowlight.dll") -or !$env:JAVA_HOME) {
    throw 'Prepare the developer shell and run :apps:desktop:prepareAndroidProbe first.'
}
$dir=New-Item -ItemType Directory -Path "$root/build/verification/lifecycle" -Force
$report=Join-Path $dir.FullName ("samples-"+[Guid]::NewGuid().ToString('N')+".csv")
$javaArgs=@('--enable-native-access=ALL-UNNAMED','-XX:-UsePerfData','-Xmx384m',
    "-Duser.home=$app/data","-Djava.io.tmpdir=$app/data/temp",'-cp',"$classes;$app/bin/app/*",
    'io.github.zhaibingye.flowlight.desktop.LifecycleProbe',$app,$Rounds,$PlaySeconds,$HoldSeconds)
$passed=$false
& "$env:JAVA_HOME/bin/java.exe" @javaArgs | ForEach-Object {
    if ($_ -eq 'PASS lifecycle') { $passed=$true }
    elseif ($_ -match '^CHECK (\d+) (play|held|idle|closed) ((?:\d+ ){8}\d+)$') {
        $stage=$Matches[2]
        $values=$Matches[3].Split(' ')
        # Use only this probe's PID. The process may have exited before the final sample is read.
        $process=Get-Process -Id ([int]$Matches[1]) -ErrorAction SilentlyContinue
        $row=[pscustomobject]@{
            stage=$stage; round=[int]$values[0]; elapsedMs=[long]$values[1]; heapKiB=[long]$values[2]
            mediaWorkers=[int]$values[3]; readers=[int]$values[4]; pictures=[long]$values[5]
            audioPackets=[long]$values[6]; streams=[int]$values[7]; recoveries=[int]$values[8]
            handles=$process.HandleCount; privateKiB=if ($process) {[long]($process.PrivateMemorySize64/1024)}
        }
        $row | Export-Csv -LiteralPath $report -Append
        "$stage round $($row.round), workers $($row.mediaWorkers), readers $($row.readers), handles $($row.handles)"
        if ($process) { $process.Dispose() }
    }
}
if ($LASTEXITCODE -or !$passed) { throw "Lifecycle check failed. Inspect partial data if present at $report" }
$rows=Import-Csv -LiteralPath $report
if (@($rows | Where-Object stage -EQ idle).Count -ne $Rounds -or $rows[-1].stage -ne 'closed') {
    throw 'Incomplete lifecycle sample set'
}
"Verified $Rounds cycles. Report $report"
