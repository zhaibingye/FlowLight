#Requires -Version 7.4
# Build and verify a local development set. Never signs with a release key or publishes files.
[CmdletBinding()]
param(
    [switch]$Offline,
    [switch]$RebuildAvc,
    [switch]$CheckCompatibility,
    [ValidatePattern('^\d+\.\d+\.\d+([.-][a-z0-9]+)*$')][string]$PreviousVersion,
    [string]$OutputDirectory = "$PSScriptRoot/../build/artifacts",
    [string]$FFmpegArchive = (Join-Path $HOME 'develop/FlowLight/ffmpeg-9.1.tar.xz')
)
$ErrorActionPreference = 'Stop'
if ($CheckCompatibility -and !$PreviousVersion) { throw 'Compatibility checks require -PreviousVersion' }
$root = (Resolve-Path -LiteralPath "$PSScriptRoot/..").Path
$out = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputDirectory)
$catalog = Get-Content -LiteralPath "$root/gradle/libs.versions.toml" -Raw
if ($catalog -notmatch '(?m)^app\s*=\s*"([0-9]+\.[0-9]+\.[0-9]+[-.a-z0-9]*)"') { throw 'Invalid version' }
$version = $Matches[1]
$manifest = "SHA256SUMS-$version.txt"
if (Test-Path -LiteralPath "$out/$manifest") { throw "Already verified $version. Choose a new -OutputDirectory." }

function Assert-CommandSucceeded([string]$Step) {
    if ($LASTEXITCODE -ne 0) { throw "$Step failed with exit code $LASTEXITCODE" }
}

function Get-TestCounts {
    $counts = [ordered]@{}
    $suites = [ordered]@{
        coreJvm='shared/core/build/test-results/jvmTest'
        coreHost='shared/core/build/test-results/testAndroidHostTest'
        transport='shared/transport/build/test-results/jvmTest'
        desktop='build/verification/desktop'
    }
    foreach ($item in $suites.GetEnumerator()) {
        $count = 0
        foreach ($file in Get-ChildItem -LiteralPath $item.Value -Filter 'TEST-*.xml') {
            $suite = ([xml](Get-Content -LiteralPath $file.FullName -Raw)).testsuite
            if ([int]$suite.errors + [int]$suite.failures + [int]$suite.skipped -ne 0) {
                throw "Failed or skipped tests in $($file.Name)"
            }
            $count += [int]$suite.tests
        }
        if (!$count) { throw "No test results for $($item.Key)" }
        $counts[$item.Key] = $count
    }
    foreach ($module in 'apps/android-receiver','apps/android-sender','platform/android-media') {
        $xml = [xml](Get-Content -LiteralPath "$module/build/reports/lint-results-debug.xml" -Raw)
        if ($xml.SelectNodes('//issue').Count) { throw "Review Lint results for $module" }
    }
    return $counts
}

# Stage locally. Only a fully verified set is given a checksum manifest.
$stage = Join-Path $root ('build/distribution/checked-' + [Guid]::NewGuid().ToString('N'))
$packages = [Collections.Generic.List[object]]::new()

Push-Location -LiteralPath $root
try {
    & "$PSScriptRoot/Use-FlowLight.ps1"
    if ($RebuildAvc) {
        & "$PSScriptRoot/build-avc.cmd"
        Assert-CommandSucceeded 'FFmpeg build'
    }
    foreach ($abi in 'armeabi-v7a','arm64-v8a','x86','x86_64') {
        if (!(Test-Path -LiteralPath "platform/ffmpeg/generated/jniLibs/$abi/libflowavc.so" -PathType Leaf)) {
            throw "Missing $abi decoder. Prepare a verified FFmpeg source tree and run tools/build-avc.cmd."
        }
    }
    $tasks = @('--console=plain','--max-workers=3','-Pflowlight.abiSplits=true',
        ':verifyRuntimeInventory',':shared:core:allTests',':shared:transport:jvmTest',':apps:desktop:test',
        ':apps:desktop:prepareAndroidProbe',':apps:desktop:portableZip',':apps:android-receiver:assembleLite',
        ':apps:android-receiver:assembleBenchmark',':apps:android-sender:assembleDebug',
        ':apps:android-receiver:assembleLiteRelease',':apps:android-receiver:assembleRelease',':apps:android-sender:assembleRelease',
        ':apps:android-receiver:lintLiteRelease',':apps:android-receiver:lintRelease',':apps:android-sender:lintRelease',':platform:android-media:lintRelease',
        ':apps:android-receiver:lintDebug',':apps:android-sender:lintDebug',':platform:android-media:lintDebug')
    if ($Offline) { $tasks += '--offline' }
    & .\gradlew.bat @tasks
    Assert-CommandSucceeded 'Gradle'
    $counts = Get-TestCounts
    $unsigned = @(& "$PSScriptRoot/Test-ReleaseBuild.ps1")
    if ($unsigned.Count -ne 7) { throw 'Incomplete unsigned Release preflight' }
    'Verified 7 unsigned Android Release outputs and Release Lint'
    & .\tools\test-windows.cmd
    Assert-CommandSucceeded 'Windows native test build'
    & .\build\windows\probe.exe --dns
    Assert-CommandSucceeded 'Synthetic DNS records'
    $desktop = "FlowLight-Windows-x64-$version-local.zip"
    $inventory = @{}
    & "$PSScriptRoot/Test-Portable.ps1" -Package "build/distribution/windows/$desktop" -ExpectedVersion $version -InventoryReport $inventory
    if (!$inventory.externalJars) { throw 'Missing Windows inventory verification' }

    $interop = $null
    if ($CheckCompatibility) {
        & "$PSScriptRoot/Test-Compatibility.ps1" -PreviousVersion $PreviousVersion
        $interop = [ordered]@{baseline=$PreviousVersion; platform='Windows JVM loopback'; directions=2
            dualMedia='synthetic'; hiddenReconnect=$true; settings=$true; trustRevocation=$true}
    }

    New-Item -ItemType Directory -Path $stage | Out-Null
    Copy-Item -LiteralPath "build/distribution/windows/$desktop" -Destination "$stage/$desktop"
    $compare = @{}
    if ($PreviousVersion) { $compare.PreviousVersion = $PreviousVersion }
    foreach ($apk in & "$PSScriptRoot/Test-AndroidSet.ps1" @compare) {
        $name = $apk.Info.file
        Copy-Item -LiteralPath $apk.Path -Destination "$stage/$name"
        $packages.Add($apk.Info)
        "Verified $name"
    }
    & "$PSScriptRoot/New-SourcePackage.ps1" -Output "$stage/FlowLight-Source-$version.zip" -FFmpegArchive $FFmpegArchive

    $jdk = Get-Content -LiteralPath "$env:JAVA_HOME/release"
    $report = [ordered]@{
        version=$version; channel='local-test'; packages=$packages; tests=$counts; androidLintIssues=0
        releasePreflight=[ordered]@{unsigned=$unsigned; lintIssues=0; published=$false}
        compatibility=$interop
        windows=[ordered]@{file=$desktop; isolatedStarts=2; inventory=$inventory
            rejected=@('incomplete','redirectedConfig','readOnlyConfig'); jdk=@($jdk -match '^(JAVA_VERSION|IMPLEMENTOR)=')}
        limits=@('No physical device or installation checks', 'Not cleared for public distribution')
    }
    $report | ConvertTo-Json -Depth 6 | Set-Content -Encoding utf8 -LiteralPath "$stage/FlowLight-Verification-$version.json"
    $files = Get-ChildItem -LiteralPath $stage -File | Sort-Object Name
    if ($files.Count -ne 10) { throw 'Incomplete distribution' }
    $lines = foreach ($file in $files) {
        (Get-FileHash -LiteralPath $file.FullName).Hash.ToLowerInvariant() + '  ' + $file.Name
    }
    New-Item -ItemType Directory -Path $out -Force | Out-Null
    foreach ($file in $files) {
        if (Test-Path -LiteralPath "$out/$($file.Name)") { throw 'Existing artifact preserved. Choose a fresh -OutputDirectory.' }
    }
    foreach ($file in $files) {
        $dest = Join-Path $out $file.Name
        [IO.File]::Move($file.FullName, $dest, $false)
        if (((Get-FileHash -LiteralPath $dest).Hash + '  ' + $file.Name) -notin $lines) { throw "Copy mismatch: $dest" }
    }
    # The manifest is only created after verifying the complete set in its destination.
    $stream = [IO.File]::Open("$out/$manifest", [IO.FileMode]::CreateNew, [IO.FileAccess]::Write)
    try {
        $bytes = [Text.Encoding]::ASCII.GetBytes(($lines -join "`n") + "`n")
        $stream.Write($bytes,0,$bytes.Length)
    } finally { $stream.Dispose() }
    & "$PSScriptRoot/Test-Distribution.ps1" -Manifest "$out/$manifest"
    "Manifest $out/$manifest"
} finally { Pop-Location }
