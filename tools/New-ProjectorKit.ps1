#Requires -Version 7.4
# Only package verified build artifacts. Never copy a portable directory used for real sessions.
using namespace System.IO.Compression
param(
    [string]$FFmpeg = 'ffmpeg',
    [string]$OutputDirectory
)
$ErrorActionPreference = 'Stop'
$project = (Resolve-Path -LiteralPath "$PSScriptRoot/..").Path
$artifacts = "$project/build/artifacts"
$config = Get-Content -LiteralPath "$project/gradle/libs.versions.toml" -Raw
if ($config -notmatch '(?m)^app\s*=\s*"([0-9]+\.[0-9]+\.[0-9]+[-.a-z0-9]*)"') { throw 'Version not found' }
$version = $Matches[1]
if (!$OutputDirectory) { $OutputDirectory = $artifacts }
$kit = [IO.Path]::GetFullPath((Join-Path $OutputDirectory "FlowLight-Projector-$version"))
if ((Test-Path -LiteralPath $kit) -or (Test-Path -LiteralPath "$kit.zip")) {
    throw 'Existing kit preserved. Specify a fresh -OutputDirectory to build another copy.'
}

$files = [ordered]@{
    "FlowLight-Receiver-$version-lite.apk" = '01-U盘/FlowLight-Lite.apk'
    "FlowLight-Receiver-$version-test.apk" = '02-备用/FlowLight-Compatible.apk'
    "FlowLight-Android-$version-debug.apk" = '03-手机/FlowLight-Android.apk'
    "FlowLight-Windows-x64-$version-local.zip" = '04-Windows'
}
$expected = Get-Content -LiteralPath "$artifacts/SHA256SUMS-$version.txt"
foreach ($name in $files.Keys) {
    $hash = (Get-FileHash -LiteralPath "$artifacts/$name" -Algorithm SHA256).Hash
    if ("$hash  $name" -notin $expected) { throw "Missing or mismatched SHA-256 for $name" }
}
$sample = "$artifacts/FlowLight-Check-720p30.mp4"
& "$PSScriptRoot/Test-ProjectorSample.ps1" -FFmpeg $FFmpeg -Sample $sample
New-Item -ItemType Directory -Path $kit | Out-Null
foreach ($name in $files.Keys) {
    $dest = Join-Path $kit $files[$name]
    if ($name.EndsWith('.apk')) {
        New-Item -ItemType Directory -Path (Split-Path $dest) | Out-Null
        Copy-Item -LiteralPath "$artifacts/$name" -Destination $dest
    } else {
        [ZipFile]::ExtractToDirectory("$artifacts/$name", $dest)
        if (!(Test-Path -LiteralPath "$dest/FlowLight/FlowLight.exe") -or
            (Test-Path -LiteralPath "$dest/FlowLight/data")) { throw 'Expected a clean portable package' }
    }
}
Copy-Item -LiteralPath $sample -Destination $kit
$guide = Get-Content -LiteralPath "$project/docs/projector-check.txt" -Encoding utf8 -Raw
"$version  $guide" | Set-Content -LiteralPath "$kit/00-先读我.txt" -Encoding utf8BOM
[ZipFile]::CreateFromDirectory($kit, "$kit.zip", [CompressionLevel]::Fastest, $true, [Text.Encoding]::UTF8)

# Compare each archived file with the staged original. Emit no device data.
$archive = [ZipFile]::OpenRead("$kit.zip")
try {
    $count = 0
    foreach ($entry in $archive.Entries) {
        if (!$entry.Name) { continue }
        $file = Join-Path (Split-Path $kit) $entry.FullName
        $stream = $entry.Open()
        try { $hash = (Get-FileHash -InputStream $stream -Algorithm SHA256).Hash }
        finally { $stream.Dispose() }
        if ((Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash -ne $hash) {
            throw "Archive mismatch in $($entry.FullName)"
        }
        $count++
    }
    if ($count -ne @(Get-ChildItem -LiteralPath $kit -File -Recurse -Force).Count) { throw 'Partial archive' }
    "Verified $count files"
} finally { $archive.Dispose() }
$sum = (Get-FileHash -LiteralPath "$kit.zip" -Algorithm SHA256).Hash.ToLowerInvariant()
"$sum  $(Split-Path $kit -Leaf).zip" | Set-Content -LiteralPath "$kit.zip.sha256" -Encoding ascii
Get-Item -LiteralPath "$kit.zip" | Select-Object Name,Length
