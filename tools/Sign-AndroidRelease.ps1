#Requires -Version 7.4
# Use only on the signing workstation after building and inspecting the current Release set.
[CmdletBinding()]
param([string]$OutputDirectory)
$ErrorActionPreference = 'Stop'
if (!$IsWindows) { throw 'This signing setup uses Windows DPAPI.' }
$root = (Resolve-Path -LiteralPath "$PSScriptRoot/..").Path
& "$PSScriptRoot/Use-FlowLight.ps1" | Out-Null
$keys = Join-Path $HOME 'develop/FlowLight/signing'
$catalog = Get-Content -LiteralPath "$root/gradle/libs.versions.toml" -Raw
$version = [regex]::Match($catalog,'(?m)^app\s*=\s*"([\d.]+(?:-[a-z0-9.]+)?)"').Groups[1].Value
$buildTools = [regex]::Match($catalog,'(?m)^buildTools\s*=\s*"([\d.]+)"').Groups[1].Value
if (!$version -or !$buildTools) { throw 'Invalid version catalog' }
$java = "$env:JAVA_HOME/bin/java.exe"
$signer = "$env:ANDROID_HOME/build-tools/$buildTools/lib/apksigner.jar"
if (!$OutputDirectory) { $OutputDirectory = "$root/build/signed/$version" }
$entries = @(& "$PSScriptRoot/Test-ReleaseBuild.ps1")
if ($entries.Count -ne 7) { throw 'Incomplete unsigned Release set' }
$out = (New-Item -Path $OutputDirectory -ItemType Directory).FullName
$certs = @{}
$hashes = foreach ($entry in $entries) {
    $id = $entry.kind -eq 'sender' ? 'sender' : 'receiver'
    $abi = ($entry.abi -and $entry.abi -notmatch ',') ? $entry.abi : ''
    $suffix = if ($id -eq 'sender') { 'Android' } elseif ($entry.kind -eq 'lite') { 'Receiver-Lite' }
        elseif ($abi) { "Receiver-$abi" } else { 'Receiver' }
    $name = "FlowLight-v$version-$suffix.apk"
    $unsigned = "$root/apps/android-$id/build/outputs/apk/$($entry.variant)/$($entry.file)"
    if ((Get-FileHash -LiteralPath $unsigned).Hash -ne $entry.sha256) { throw 'Unsigned APK changed' }
    $password = Get-Content -LiteralPath "$keys/$id.dpapi" -Raw | ConvertTo-SecureString
    try {
        $env:FLOWLIGHT_KEY_PASS = [Net.NetworkCredential]::new('', $password).Password
        & $java --enable-native-access=ALL-UNNAMED -jar $signer sign --ks "$keys/$id.p12" --ks-key-alias "flowlight-$id" --ks-pass env:FLOWLIGHT_KEY_PASS --v4-signing-enabled false --out "$out/$name" $unsigned
        if ($LASTEXITCODE) { throw "Signing failed for $name" }
    } finally {
        $env:FLOWLIGHT_KEY_PASS = $null
        $password.Dispose()
    }
    $options = @{Path="$out/$name"; Kind=$entry.kind; SignedRelease=$true}
    if ($abi) { $options.Abi = $abi }
    $apk = & "$PSScriptRoot/Test-AndroidPackage.ps1" @options
    if (!$apk.Signer -or ($certs[$id] -and $certs[$id] -ne $apk.Signer)) { throw "Wrong signer for $name" }
    $certs[$id] = $apk.Signer
    Write-Host "Signed and verified $name"
    (Get-FileHash -LiteralPath "$out/$name").Hash.ToLowerInvariant() + '  ' + $name
}
if ($certs.Count -ne 2 -or $certs.sender -eq $certs.receiver) { throw 'Expected two separate signing identities' }
$public = "$root/distribution/signers.txt"
$actual = @("receiver  $($certs.receiver)","sender  $($certs.sender)")
if (Test-Path -LiteralPath $public) {
    if (Compare-Object (Get-Content -LiteralPath $public) $actual) { throw 'Release certificate has changed' }
}
$actual | Set-Content -LiteralPath "$out/certificates.txt" -Encoding ascii
$hashes | Sort-Object | Set-Content -LiteralPath "$out/SHA256SUMS.txt" -Encoding ascii
"Verified $($hashes.Count) signed APKs at $out"
