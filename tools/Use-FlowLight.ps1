#Requires -Version 7.4
# Optional interactive developer shell setup. All changes are local to this process.
[CmdletBinding()]
param([string]$ToolsRoot = (Join-Path $HOME 'develop/FlowLight'))
$ErrorActionPreference = 'Stop'
$sdk = & "$PSScriptRoot/Get-AndroidSdk.ps1"
$javaHome = $env:JAVA_HOME
if (!$javaHome -or !(Test-Path -LiteralPath "$javaHome/bin/javac.exe")) {
    # The Java executable on PATH may be a vendor shim outside the real JDK.
    $settings = & java.exe -XshowSettings:properties -version 2>&1
    $homeLine = $settings | Select-String '^\s*java\.home\s*=\s*(.+)$' | Select-Object -First 1
    if (!$homeLine) { throw 'JDK not found. Check JAVA_HOME and PATH.' }
    $javaHome = $homeLine.Matches[0].Groups[1].Value.Trim()
}
if (!(Select-String -LiteralPath "$javaHome/release" -Pattern '^JAVA_VERSION="25[."]')) {
    throw "FlowLight requires JDK 25 LTS. Check JAVA_HOME ($javaHome)."
}
$buildTools = Join-Path $sdk 'build-tools/37.0.0'
$ndk = Join-Path $sdk 'ndk/30.0.16248370'
foreach ($path in "$javaHome/bin/javac.exe", "$javaHome/bin/jpackage.exe", "$sdk/platforms/android-37.2/android.jar",
        "$buildTools/aapt2.exe", "$sdk/platform-tools/adb.exe") {
    if (!(Test-Path -LiteralPath $path -PathType Leaf)) { throw "Missing build component $path" }
}
$dirs = @("$javaHome/bin", "$sdk/cmdline-tools/latest/bin", "$sdk/platform-tools", $buildTools,
          "$ToolsRoot/ffmpeg-9.1-essentials_build/bin") | Where-Object { Test-Path -LiteralPath $_ -PathType Container } |
    ForEach-Object { (Get-Item -LiteralPath $_).FullName }
$env:JAVA_HOME = $javaHome
$env:ANDROID_HOME = $sdk
if (Test-Path -LiteralPath $ndk) { $env:NDK = $ndk }
$env:Path = ($dirs + ($env:Path -split ';' | Where-Object { $_ -notin $dirs })) -join ';'
"JDK 25    $javaHome"
"Android   $sdk"
if (Test-Path -LiteralPath $ndk) { "NDK r30   $ndk" }
if (Get-Command ffmpeg.exe -ErrorAction SilentlyContinue) { & ffmpeg.exe -version | Select-Object -First 1 }
