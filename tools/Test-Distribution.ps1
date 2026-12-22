#Requires -Version 7.4
# Verify a local build against a trusted copy of its SHA256SUMS file. Does not start any application.
[CmdletBinding()]
param([Parameter(Mandatory)][string]$Manifest)
$ErrorActionPreference = 'Stop'
$file = Get-Item -LiteralPath $Manifest
if ($file.Name -cnotmatch '^SHA256SUMS-(\d+\.\d+\.\d+([.-][a-z0-9]+)*)\.txt$') { throw 'Invalid manifest name' }
$version = $Matches[1]
$expected = @(
    "FlowLight-Receiver-$version-lite.apk"
    "FlowLight-Receiver-$version-test.apk"
    foreach ($abi in 'armeabi-v7a','arm64-v8a','x86','x86_64') { "FlowLight-Receiver-$version-$abi-test.apk" }
    "FlowLight-Android-$version-debug.apk"
    "FlowLight-Windows-x64-$version-local.zip"
    "FlowLight-Source-$version.zip"
    "FlowLight-Verification-$version.json"
)
$hashes = @{}
foreach ($line in Get-Content -LiteralPath $file.FullName) {
    if ($line -notmatch '^([0-9a-f]{64})  ([a-z0-9_.-]+)$' -or $Matches[2] -cnotin $expected -or
        $hashes.ContainsKey($Matches[2])) { throw 'Malformed, unexpected or repeated manifest entry' }
    $hashes[$Matches[2]] = $Matches[1]
}
if ($hashes.Count -ne $expected.Count) { throw 'Incomplete manifest' }
foreach ($name in $expected) {
    $part = Get-Item -LiteralPath (Join-Path $file.DirectoryName $name)
    if ($part.PSIsContainer -or $part.LinkType -or (Get-FileHash -LiteralPath $part.FullName).Hash -ne $hashes[$name]) {
        throw "Checksum mismatch for $name"
    }
}
"Verified $($expected.Count) files for $version"
