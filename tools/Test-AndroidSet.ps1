#Requires -Version 7.4
# Inspect the same set of test-signed outputs in CI and local builds.
[CmdletBinding()]
param([ValidatePattern('^\d+\.\d+\.\d+([.-][a-z0-9]+)*$')][string]$PreviousVersion)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath "$PSScriptRoot/..").Path
$catalog = Get-Content -LiteralPath "$root/gradle/libs.versions.toml" -Raw
if ($catalog -notmatch '(?m)^app\s*=\s*"([0-9]+\.[0-9]+\.[0-9]+[-.a-z0-9]*)"') { throw 'Invalid version' }
$version = $Matches[1]
$abis = @('armeabi-v7a','arm64-v8a','x86','x86_64')
$baseline = "$root/build/artifacts"
if ($PreviousVersion) {
    $oldSums = Get-Content -LiteralPath "$baseline/SHA256SUMS-$PreviousVersion.txt"
}

function Get-PreviousPackage([string]$Name) {
    if (!$PreviousVersion) { return }
    $previous = "$baseline/$Name"
    $hash = (Get-FileHash -LiteralPath $previous).Hash
    if ("$hash  $Name" -notin $oldSums) { throw "Invalid previous package: $Name" }
    return $previous
}

$certificates = @{}
function Test-Package([string]$Name, [string]$Apk, [string]$Kind, [string]$Architecture, [string]$PreviousName) {
    $options = @{ Path=$Apk; Kind=$Kind }
    if ($Architecture) { $options.Abi = $Architecture }
    if ($PreviousVersion) { $options.PreviousPath = Get-PreviousPackage $PreviousName }
    $identity = & "$PSScriptRoot/Test-AndroidPackage.ps1" @options
    $id = $identity.Package
    if ($certificates.ContainsKey($id) -and $certificates[$id] -ne $identity.Signer) {
        throw "APK signing certificates differ for $id"
    }
    $certificates[$id] = $identity.Signer
    [PSCustomObject]@{Path=(Resolve-Path -LiteralPath $Apk).Path; Info=[ordered]@{
        file=$Name; package=$id; version=$identity.Version; code=$identity.Code
        minSdk=$identity.Minimum; abi=$identity.Abi; signing='test'; checkedAgainst=$PreviousVersion}}
}

Push-Location -LiteralPath $root
try {
    $receiver = 'apps/android-receiver/build/outputs/apk'
    $previousReceiver = "FlowLight-Receiver-$PreviousVersion-test.apk"
    Test-Package "FlowLight-Receiver-$version-test.apk" "$receiver/benchmark/android-receiver-universal-benchmark.apk" test '' $previousReceiver
    foreach ($abi in $abis) {
        Test-Package "FlowLight-Receiver-$version-$abi-test.apk" "$receiver/benchmark/android-receiver-$abi-benchmark.apk" test $abi $previousReceiver
    }
    Test-Package "FlowLight-Receiver-$version-lite.apk" "$receiver/lite/android-receiver-universal-lite.apk" lite '' "FlowLight-Receiver-$PreviousVersion-lite.apk"
    Test-Package "FlowLight-Android-$version-debug.apk" 'apps/android-sender/build/outputs/apk/debug/android-sender-debug.apk' sender '' "FlowLight-Android-$PreviousVersion-debug.apk"
} finally { Pop-Location }
