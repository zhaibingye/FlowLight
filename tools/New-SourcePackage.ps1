#Requires -Version 7.4
using namespace System.IO.Compression
# Package the working sources, including new files that have not yet been committed.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Output,
    [string]$FFmpegArchive = (Join-Path $HOME 'develop/FlowLight/ffmpeg-9.1.tar.xz'),
    [string]$AvcBuild = $(if ($env:AVC_BUILD) { $env:AVC_BUILD } else { Join-Path $HOME 'develop/FlowLight/avc-91-r30' })
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath "$PSScriptRoot/..").Path
$target = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Output)
$expected = '1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433'
if ((Get-FileHash -LiteralPath $FFmpegArchive).Hash -ne $expected) { throw 'Wrong FFmpeg 9.1 source archive' }
if (!(Test-Path -LiteralPath "$FFmpegArchive.asc" -PathType Leaf)) { throw 'Missing upstream FFmpeg signature' }

# Only source, build, documentation and licensing inputs. Never traverse generated libraries or app data.
$allowed = @(
    '^(README\.md|CONTRIBUTING\.md|CHANGELOG\.md|AGENTS\.md|LICENSE|\.gitattributes|\.gitignore|gradle\.properties|settings\.gradle\.kts|build\.gradle\.kts|gradlew(?:\.bat)?)$',
    '^gradle/(libs\.versions\.toml|wrapper/gradle-wrapper\.(jar|properties))$',
    '^\.github/workflows/verify\.yml$',
    '^(apps|shared|platform)/[\w-]+/(build\.gradle\.kts|src/[\w./-]+\.(kt|xml|pro))$',
    '^apps/android-receiver/src/main/res/raw/calibration\.mp4$',
    '^platform/windows-media/(tests/)?[\w.-]+\.(h|cpp)$',
    '^platform/ffmpeg/(avc\.c|README\.md|notices/licenses/FFmpeg\.md)$',
    '^tools/[\w.-]+\.(ps1|cmd|sh)$',
    '^docs/[\w.-]+\.(md|txt)$',
    '^distribution/signers\.txt$',
    '^distribution/[\w-]+/licenses/[\w.-]+\.(md|txt)$'
) -join '|'
$paths = & git -C $root -c core.quotepath=false ls-files --cached --others --exclude-standard
if ($LASTEXITCODE) { throw 'Use a local Git working tree to create a source archive.' }
$files = [ordered]@{}
foreach ($relative in $paths | Sort-Object -Unique) {
    if ($relative -match '^docs/(design|testing)/[^/]+\.png$') { continue }
    if ($relative -cnotmatch $allowed -or $relative -match '(^|/)(\.\.|build|generated|data)(/|$)') {
        throw "Review unclassified file before packaging: $relative"
    }
    $file = Get-Item -LiteralPath (Join-Path $root $relative) -Force
    if ($file.LinkType -or $file.PSIsContainer) { throw "Unexpected link or directory: $relative" }
    if ($file.Extension -notin '.jar','.mp4') {
        $text = [IO.File]::ReadAllText($file.FullName)
        if ($text -match '(?im)-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----|^\s*(sdk\.dir|storePassword|keyPassword)\s*=|[A-Z]:[\\/]Users[\\/][^$%<]') {
            throw "Review possible local configuration in $relative"
        }
    }
    $files[$relative] = $file.FullName
}
foreach ($required in 'LICENSE','gradlew','gradlew.bat','gradle/wrapper/gradle-wrapper.jar','tools/build-avc.sh',
    'apps/android-receiver/src/main/res/raw/calibration.mp4','platform/ffmpeg/avc.c','platform/windows-media/bridge.cpp',
    'distribution/common/licenses/BouncyCastle.md','apps/desktop/build.gradle.kts') {
    if (!$files.Contains($required)) { throw "Missing input $required" }
}
$files['third-party/ffmpeg-9.1.tar.xz'] = (Resolve-Path -LiteralPath $FFmpegArchive).Path
$files['third-party/ffmpeg-9.1.tar.xz.asc'] = (Resolve-Path -LiteralPath "$FFmpegArchive.asc").Path
$configs = @{}
foreach ($abi in 'armeabi-v7a','arm64-v8a','x86','x86_64') {
    $folder = if ($abi -eq 'x86') { 'x86-pic' } else { $abi }
    $built = Join-Path $AvcBuild $folder
    $configuration = Get-Content -LiteralPath "$built/configure-summary.txt" -Raw
    if ($configuration -notmatch '(?m)^License: LGPL version 2\.1 or later\s*$' -or
        $configuration -notmatch '(?m)^network support\s+no\s*$' -or
        $configuration -notmatch 'Enabled decoders:\s+h264\s+Enabled encoders:') { throw "Unexpected FFmpeg settings: $abi" }
    if ((Get-FileHash -LiteralPath "$built/libflowavc.so").Hash -ne
        (Get-FileHash -LiteralPath "$root/platform/ffmpeg/generated/jniLibs/$abi/libflowavc.so").Hash) {
        throw "Library and build record do not match for $abi"
    }
    $configuration = $configuration -replace '(?m)^source path\s+.*$', 'source path               <FFSRC>'
    if ($configuration -match '(?i)[\\/]Users[\\/]|[\\/]home[\\/]') { throw 'Local path in configure summary' }
    $configs["third-party/configure-$abi.txt"] = $configuration
}

# CreateNew avoids overwriting a previously checked archive.
$stream = [IO.File]::Open($target, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write)
try {
    $zip = [ZipArchive]::new($stream, [ZipArchiveMode]::Create, $true)
    try {
        foreach ($path in $files.Keys) {
            $entry = [ZipFileExtensions]::CreateEntryFromFile($zip, $files[$path], "FlowLight/$path")
            if ($path -eq 'gradlew' -or $path.EndsWith('.sh')) { $entry.ExternalAttributes = -2115174400 }
        }
        foreach ($name in $configs.Keys | Sort-Object) {
            $writer = [IO.StreamWriter]::new($zip.CreateEntry("FlowLight/$name").Open())
            try { $writer.Write($configs[$name]) } finally { $writer.Dispose() }
        }
    } finally { $zip.Dispose() }
} finally { $stream.Dispose() }

$check = [ZipFile]::OpenRead($target)
try {
    if ($check.Entries.Count -ne $files.Count + $configs.Count) { throw 'Source file count mismatch' }
    foreach ($path in $files.Keys) {
        $inputStream = $check.GetEntry("FlowLight/$path").Open()
        try { $sum = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($inputStream)) }
        finally { $inputStream.Dispose() }
        if ($sum -ne (Get-FileHash -LiteralPath $files[$path]).Hash) { throw "Source changed during packaging: $path" }
    }
    "Verified $($check.Entries.Count) source and configuration entries"
} finally { $check.Dispose() }
