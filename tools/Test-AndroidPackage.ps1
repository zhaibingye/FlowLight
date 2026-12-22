#Requires -Version 7.4
using namespace System.IO.Compression

# Verify build outputs in place. The verifier never signs, installs, or modifies an APK.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$Path,
    [Parameter(Mandatory)][ValidateSet('lite','test','sender')][string]$Kind,
    [ValidateSet('armeabi-v7a','arm64-v8a','x86','x86_64')][string]$Abi,
    [switch]$UnsignedRelease,
    [switch]$SignedRelease,
    [string]$PreviousPath
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath "$PSScriptRoot/..").Path
$catalog = Get-Content -LiteralPath "$root/gradle/libs.versions.toml" -Raw
function Read-Version([string]$Key) {
    $value = [regex]::Match($catalog, '(?m)^' + $Key + '\s*=\s*"([^"]+)"')
    if (!$value.Success) { throw "Missing $Key in version catalog" }
    $value.Groups[1].Value
}
$sdk = & "$PSScriptRoot/Get-AndroidSdk.ps1"
$tools = Join-Path $sdk ('build-tools/' + (Read-Version 'buildTools'))
$exe = if ($IsWindows) { '.exe' } else { '' }
$version = Read-Version 'app'
$code = [int](Read-Version 'appCode')
$sender = $Kind -eq 'sender'
$package = if ($sender) { 'io.github.zhaibingye.flowlight.sender' } else { 'io.github.zhaibingye.flowlight.receiver' }
$minimum = if ($sender) { 26 } else { 24 }
if ($UnsignedRelease -and ($PreviousPath -or $SignedRelease)) { throw 'Unsigned APK cannot be used for upgrade or signed checks' }
if ($Kind -eq 'lite' -or ($Kind -eq 'test' -and !$UnsignedRelease -and !$SignedRelease)) { $version += "-$Kind" }
if ($Abi -and $Kind -ne 'test') { throw 'Only the compatible receiver is split by ABI.' }
$machines = [ordered]@{'armeabi-v7a'=40; 'arm64-v8a'=183; 'x86'=3; 'x86_64'=62}

function Read-ApkIdentity([string]$File) {
    $argsForSigner = @('--enable-native-access=ALL-UNNAMED','-jar',"$tools/lib/apksigner.jar",'verify','--verbose','--print-certs',$File)
    $certificate = $null
    if ($UnsignedRelease) {
        # Accept only the expected Build Tools response for the unsigned AGP output.
        $PSNativeCommandUseErrorActionPreference = $false
        $result = & java @argsForSigner 2>&1 | ForEach-Object { $_.ToString() }
        if ($LASTEXITCODE -ne 1 -or ($result -join "|") -cne "DOES NOT VERIFY|ERROR: Missing META-INF/MANIFEST.MF") {
            throw "Expected an unsigned APK with no signature metadata: $File"
        }
    } else {
        $result = & java @argsForSigner
        if ($LASTEXITCODE -or !($result -match 'v2 scheme.*true') -or !($result -match '^Number of signers: 1$')) {
            throw "Expected a valid single-signer v2 APK: $File"
        }
        $certs = @($result | ForEach-Object {
            if ($_ -match 'certificate SHA-256 digest: ([0-9a-f]{64})$') { $Matches[1] }
        } | Sort-Object -Unique)
        if ($certs.Count -ne 1) { throw "Cannot confirm the certificate for $File" }
        $certificate = $certs[0]
    }
    # Windows Build Tools can reject non-ASCII absolute paths even when Java opens the same APK.
    Push-Location -LiteralPath (Split-Path -LiteralPath $File)
    try { $info = & "$tools/aapt$exe" dump badging (Split-Path -Leaf $File) }
    finally { Pop-Location }
    if ($LASTEXITCODE -or $info[0] -notmatch "^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'") {
        throw "Invalid Android manifest in $File"
    }
    $id = [PSCustomObject]@{Package=$Matches[1]; Code=[int]$Matches[2]; Version=$Matches[3]; Cert=$certificate}
    if (($UnsignedRelease -or $SignedRelease) -and ($info -match '^application-debuggable')) { throw "Debuggable APK: $File" }
    if ($id.Package -cne $package -or !($info -match "^sdkVersion:'$minimum'$") -or
        !($info -match "^targetSdkVersion:'37'$")) { throw "Unexpected package or SDK level in $File" }
    return $id
}

function Read-ApkBytes([ZipArchiveEntry]$Entry) {
    if (!$Entry -or $Entry.Length -lt 1 -or $Entry.Length -gt 32MB) { throw 'Missing or oversized APK entry' }
    $source = $Entry.Open()
    $buffer = [IO.MemoryStream]::new()
    try { $source.CopyTo($buffer); return ,$buffer.ToArray() }
    finally { $source.Dispose(); $buffer.Dispose() }
}

function Test-AndroidElf([byte[]]$Data, [string]$Architecture) {
    # ELF32 and ELF64 use different program header offsets. All four targets are little endian.
    $wide = $Architecture -in 'arm64-v8a','x86_64'
    $class = if ($wide) { 2 } else { 1 }
    if ($Data.Length -lt 64 -or [BitConverter]::ToUInt32($Data,0) -ne 0x464c457f -or
        $Data[4] -ne $class -or $Data[5] -ne 1 -or [BitConverter]::ToUInt16($Data,16) -ne 3 -or
        [BitConverter]::ToUInt16($Data,18) -ne $machines[$Architecture]) { throw "ELF ABI mismatch: $Architecture" }
    if ($wide) {
        $table = [BitConverter]::ToUInt64($Data,32)
        $stride = [BitConverter]::ToUInt16($Data,54)
        $count = [BitConverter]::ToUInt16($Data,56)
    } else {
        $table = [BitConverter]::ToUInt32($Data,28)
        $stride = [BitConverter]::ToUInt16($Data,42)
        $count = [BitConverter]::ToUInt16($Data,44)
    }
    if ($table + [long]$stride * $count -gt $Data.Length -or $stride -ne ($wide ? 56 : 32)) {
        throw "Invalid program header table: $Architecture"
    }
    $loads = 0
    for ($i=0; $i -lt $count; $i++) {
        $p = [int]$table + $stride * $i
        if ([BitConverter]::ToUInt32($Data,$p) -ne 1) { continue }
        $loads++
        if ($wide) {
            $align = [BitConverter]::ToUInt64($Data,$p+48)
            $offset = [BitConverter]::ToUInt64($Data,$p+8)
            $address = [BitConverter]::ToUInt64($Data,$p+16)
        } else {
            $align = [BitConverter]::ToUInt32($Data,$p+28)
            $offset = [BitConverter]::ToUInt32($Data,$p+4)
            $address = [BitConverter]::ToUInt32($Data,$p+8)
        }
        if ($align -lt 16384 -or ($align -band ($align-1)) -ne 0 -or $address % 16384 -ne $offset % 16384) {
            throw "ELF LOAD alignment below 16 KiB: $Architecture"
        }
    }
    if (!$loads) { throw "No loadable segment: $Architecture" }
}

$apk = (Resolve-Path -LiteralPath $Path).Path
$current = Read-ApkIdentity $apk
if ($current.Code -ne $code -or $current.Version -cne $version) { throw "Wrong application version: $Path" }
if ($PreviousPath) {
    $old = Read-ApkIdentity (Resolve-Path -LiteralPath $PreviousPath).Path
    if ($old.Cert -ne $current.Cert -or $old.Code -ge $code) { throw "Upgrade signer or versionCode mismatch: $Path" }
}
Push-Location -LiteralPath (Split-Path -LiteralPath $apk)
try { & "$tools/zipalign$exe" -c -P 16 4 (Split-Path -Leaf $apk) }
finally { Pop-Location }
if ($LASTEXITCODE) { throw "APK alignment failed: $Path" }
$archive = [ZipFile]::OpenRead($apk)
try {
    if ($UnsignedRelease -and ($archive.Entries.FullName -match '^META-INF/(MANIFEST\.MF|[^/]+\.(RSA|DSA|EC|SF))$')) {
        throw 'Unexpected signature metadata in unsigned APK'
    }
    $expected = @($machines.Keys)
    if ($Abi) { $expected = @($Abi) }
    if ($Kind -eq 'lite') { $expected = @() }
    $library = if ($sender) { 'libandroidx.graphics.path.so' } else { 'libflowavc.so' }
    $native = @($archive.Entries | Where-Object { $_.FullName.StartsWith('lib/') -and $_.Name })
    if ($native.Count -ne $expected.Count) { throw "Unexpected native payload: $Path" }
    foreach ($arch in $expected) {
        $bytes = Read-ApkBytes $archive.GetEntry("lib/$arch/$library")
        Test-AndroidElf $bytes $arch
        if (!$sender) {
            & "$PSScriptRoot/Assert-NoBuildPath.ps1" -Bytes $bytes -Name "$arch/$library"
            $original = Get-FileHash -LiteralPath "$root/platform/ffmpeg/generated/jniLibs/$arch/$library"
            $actual = [Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($bytes))
            if ($actual -ne $original.Hash) { throw "AVC library mismatch: $arch" }
        }
    }
    $app = if ($sender) { 'android-sender' } else { 'android-receiver' }
    $folders = @("distribution/common", "distribution/$app")
    if ($Kind -eq 'test') { $folders += 'platform/ffmpeg/notices','platform/ffmpeg/generated/assets' }
    foreach ($folder in $folders) {
        foreach ($file in Get-ChildItem -LiteralPath "$root/$folder/licenses" -File) {
            $data = Read-ApkBytes $archive.GetEntry("assets/licenses/$($file.Name)")
            if ([Convert]::ToHexString([Security.Cryptography.SHA256]::HashData($data)) -ne
                (Get-FileHash -LiteralPath $file.FullName).Hash) { throw "Notice mismatch: $($file.Name)" }
        }
    }
    if ($Kind -eq 'test' -and !$archive.GetEntry('assets/licenses/FFmpeg-LGPL-2.1.txt')) { throw 'Missing FFmpeg license' }
    if ($Kind -eq 'lite' -and ($archive.Entries.FullName -match '^assets/licenses/FFmpeg')) { throw 'FFmpeg in Lite' }
} finally { $archive.Dispose() }
# Compare this certificate in memory with sibling APKs. Do not persist a local signing identity.
[PSCustomObject]@{ Package=$package; Version=$version; Code=$code; Minimum=$minimum; Signer=$current.Cert; Abi=($expected -join ',') }
