#Requires -Version 7.4
# A build-readiness check only. Unsigned outputs never enter the installable test directory.
[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath "$PSScriptRoot/..").Path
foreach ($module in 'apps/android-receiver','apps/android-sender','platform/android-media') {
    $report = [xml](Get-Content -LiteralPath "$root/$module/build/reports/lint-results-release.xml" -Raw)
    if (!$report.issues -or $report.SelectNodes('//issue').Count) { throw "Review Release lint report: $module" }
}
$liteReport = [xml](Get-Content -LiteralPath "$root/apps/android-receiver/build/reports/lint-results-liteRelease.xml" -Raw)
if (!$liteReport.issues -or $liteReport.SelectNodes('//issue').Count) { throw 'Review Lite Release lint results' }
foreach ($build in 'android-receiver','android-sender','liteRelease') {
    $lite = $build -eq 'liteRelease'
    $app = $lite ? 'android-receiver' : $build
    $variant = $lite ? 'liteRelease' : 'release'
    $dir = "$root/apps/$app/build/outputs/apk/$variant"
    $meta = Get-Content -LiteralPath "$dir/output-metadata.json" -Raw | ConvertFrom-Json
    $names = [ordered]@{}
    $kind = 'sender'
    if ($lite) {
        $kind = 'lite'
        $names['android-receiver-universal-liteRelease-unsigned.apk'] = ''
    } elseif ($app -eq 'android-receiver') {
        $kind = 'test'
        $names['android-receiver-universal-release-unsigned.apk'] = ''
        foreach ($abi in 'armeabi-v7a','arm64-v8a','x86','x86_64') {
            $names["android-receiver-$abi-release-unsigned.apk"] = $abi
        }
    } else { $names['android-sender-release-unsigned.apk'] = '' }
    if ($meta.variantName -cne $variant -or $meta.artifactType.type -cne 'APK' -or
        $meta.elements.Count -ne $names.Count -or @(Get-ChildItem -LiteralPath $dir -Filter '*.apk' -File).Count -ne $names.Count) {
        throw "Unexpected release outputs: $app"
    }
    foreach ($name in $names.Keys) {
        $item = @($meta.elements | Where-Object outputFile -CEQ $name)
        $abi = $names[$name]
        if ($item.Count -ne 1 -or $item[0].filters.Count -ne ($abi ? 1 : 0) -or
            ($abi -and ($item[0].filters[0].filterType -cne 'ABI' -or $item[0].filters[0].value -cne $abi))) {
            throw "Incorrect ABI metadata: $name"
        }
        $options = @{Path="$dir/$name"; Kind=$kind; UnsignedRelease=$true}
        if ($abi) { $options.Abi = $abi }
        $identity = & "$PSScriptRoot/Test-AndroidPackage.ps1" @options
        if ($identity.Signer -or $meta.applicationId -cne $identity.Package -or
            $item[0].versionCode -ne $identity.Code -or $item[0].versionName -cne $identity.Version) {
            throw "Release metadata mismatch: $name"
        }
        [ordered]@{file=$name; kind=$kind; variant=$variant; package=$identity.Package; code=$identity.Code; abi=$identity.Abi
            sha256=(Get-FileHash -LiteralPath "$dir/$name").Hash.ToLowerInvariant()}
    }
}
