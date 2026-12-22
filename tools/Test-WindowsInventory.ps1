#Requires -Version 7.4
# Inspect an extracted local build. Neither the Gradle cache nor a JVM is required.
[CmdletBinding()]
param([Parameter(Mandatory)][string]$Install)
$ErrorActionPreference = 'Stop'
$source = "$PSScriptRoot/../distribution/desktop/licenses"
$app = "$Install/bin/app"
$runtime = "$Install/bin/runtime"
foreach ($file in 'modules.txt','artifacts.txt') {
    if ((Get-FileHash -LiteralPath "$source/$file").Hash -ne (Get-FileHash -LiteralPath "$Install/licenses/$file").Hash) {
        throw "Missing or stale inventory $file"
    }
}
$graph = @(Get-Content -LiteralPath "$source/modules.txt")
$expected = [Collections.Generic.Dictionary[string,string]]::new()
foreach ($row in Get-Content -LiteralPath "$source/artifacts.txt") {
    if ($row -cnotmatch '^([0-9a-f]{64})  ([\w.-]+:[\w.-]+:[\w.+-]+)  ([\w.+-]+)$') { throw 'Malformed artifact entry' }
    $hash, $coordinate, $name = $Matches[1], $Matches[2], $Matches[3]
    if ($coordinate -cnotin $graph) { throw "Unknown component $coordinate" }
    $group, $module, $version = $coordinate.Split(':')
    if ($name -cne "$module-$version.jar" -and
        !($group -ceq 'org.jetbrains.skiko' -and $module -ceq 'skiko-awt-runtime-all' -and
          $name -cin 'skiko-windows-x64.dll','skiko-windows-x64.dll.sha256','icudtl.dat')) {
        throw "Unexpected artifact name for $coordinate"
    }
    $expected.Add("$hash $name", $coordinate)
}

# The two runtime-desktop artifacts share a filename. Match by both name and content.
$project = @('core-jvm.jar','desktop.jar','sender-ui-jvm.jar','transport-jvm.jar')
$external = 0
$payloads = 0
$classpath = [Collections.Generic.HashSet[string]]::new()
foreach ($line in Get-Content -LiteralPath "$app/FlowLight.cfg") {
    if ($line -notmatch '^\s*app\.classpath\s*=') { continue }
    if ($line -cnotmatch '^app\.classpath=\$APPDIR\\([\w.+-]+\.jar)$') { throw 'Unexpected classpath entry' }
    if (!$classpath.Add($Matches[1])) { throw 'Duplicate classpath entry' }
}
foreach ($file in Get-ChildItem -LiteralPath $app -File -Recurse -Force) {
    if ($file.DirectoryName -ne [IO.Path]::GetFullPath($app)) {
        if ($file.Extension -in '.jar','.dll','.exe') { throw "Unexpected nested binary $($file.Name)" }
        continue
    }
    if ($file.Name -cin '.jpackage.xml','FlowLight.cfg') { continue }
    $name = $file.Name
    if ($file.Extension -ceq '.jar') {
        if (!$classpath.Remove($name)) { throw "Unlisted jar $name" }
        $name = $name -creplace '-[0-9a-f]{16,32}\.jar$', '.jar'
        if ($name -cin $project) {
            $project = @($project | Where-Object { $_ -cne $name })
            continue
        }
        $external++
    } else { $payloads++ }
    $hash = (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
    if (!$expected.Remove("$hash $name")) { throw "Unrecognized or modified payload $name" }
}
if ($project.Count -or $expected.Count -or $classpath.Count) { throw 'Incomplete Windows application inventory' }
if ((Get-Content -LiteralPath "$app/skiko-windows-x64.dll.sha256" -Raw).Trim() -ne
    (Get-FileHash -LiteralPath "$app/skiko-windows-x64.dll").Hash) { throw 'Skiko checksum mismatch' }

$modules = @(Get-Content -LiteralPath "$runtime/release" | Where-Object { $_ -cmatch '^MODULES=' })
if ($modules.Count -ne 1 -or $modules[0] -cnotmatch '^MODULES="([a-z0-9. ]+)"$') { throw 'Invalid runtime module list' }
$names = $Matches[1].Split(' ')
foreach ($module in $names) {
    if ($module -notmatch '^(java|jdk)\.[a-z.0-9]+$' -or !(Get-Item -LiteralPath "$runtime/legal/$module/LICENSE").Length) {
        throw "Missing runtime license for $module"
    }
}
[ordered]@{
    externalJars=$external; skikoPayloads=$payloads; runtimeModules=$names.Count
    inventorySha256=(Get-FileHash -LiteralPath "$source/artifacts.txt").Hash.ToLowerInvariant()
    runtimeLicenseSha256=(Get-FileHash -LiteralPath "$runtime/legal/java.base/LICENSE").Hash.ToLowerInvariant()
}
