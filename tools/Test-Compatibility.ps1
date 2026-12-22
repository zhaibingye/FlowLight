#Requires -Version 7.4
# Runs only local, trusted development builds. No real installations or user profiles are opened.
[CmdletBinding()]
param([Parameter(Mandatory)][ValidatePattern('^\d+\.\d+\.\d+([.-][a-z0-9]+)*$')][string]$PreviousVersion)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath "$PSScriptRoot/..").Path
$catalog = Get-Content -LiteralPath "$root/gradle/libs.versions.toml" -Raw
if ($catalog -notmatch '(?m)^app\s*=\s*"([0-9]+\.[0-9]+\.[0-9]+[-.a-z0-9]*)"') { throw 'Invalid version' }
$version = $Matches[1]
if ($version -eq $PreviousVersion) { throw 'Expected distinct versions' }
$name = "FlowLight-Windows-x64-$PreviousVersion-local.zip"
$old = "$root/build/artifacts/$name"
$manifest = Get-Content -LiteralPath "$root/build/artifacts/SHA256SUMS-$PreviousVersion.txt"
if (((Get-FileHash -LiteralPath $old).Hash + '  ' + $name) -notin $manifest) { throw 'Previous ZIP does not match baseline' }
$new = "$root/build/distribution/windows/FlowLight-Windows-x64-$version-local.zip"
$classes = (Get-Content -LiteralPath "$root/build/windows/probe-classpath.txt" -Raw).Trim()
$parent = (New-Item -ItemType Directory -Path "$root/build/compatibility" -Force).FullName
$dir = New-Item -ItemType Directory -Path (Join-Path $parent ('probe-' + [Guid]::NewGuid().ToString('N')))
function Expand-Build([string]$Zip, [string]$Label, [string]$Expected) {
    $dest = Join-Path $dir.FullName $Label
    [IO.Compression.ZipFile]::ExtractToDirectory($Zip, $dest)
    $app = (Get-Item -LiteralPath "$dest/FlowLight").FullName
    if ("java-options=-Dflowlight.version=$Expected" -cnotin (Get-Content -LiteralPath "$app/bin/app/FlowLight.cfg")) {
        throw 'Unexpected version in portable image'
    }
    return $app
}
try {
    $previous = Expand-Build $old 'previous' $PreviousVersion
    $candidate = Expand-Build $new 'current' $version
    $scratch = (New-Item -ItemType Directory -Path (Join-Path $dir.FullName 'fixture')).FullName
    & "$env:JAVA_HOME/bin/java.exe" --enable-native-access=ALL-UNNAMED "-Duser.home=$scratch" "-Djava.io.tmpdir=$scratch" -XX:-UsePerfData `
        -cp "$classes;$candidate/bin/app/*" io.github.zhaibingye.flowlight.desktop.CompatibilityProbe $candidate $previous $scratch
    if ($LASTEXITCODE) { throw "Compatibility probe failed with exit code $LASTEXITCODE" }
} finally {
    $base = Get-Item -LiteralPath $dir.FullName -Force
    if ($base.Parent.FullName -ne $parent -or $base.Name -notmatch '^probe-[0-9a-f]{32}$' -or
        $base.LinkType -or $base.Parent.LinkType -or
        (Get-ChildItem -LiteralPath $base.FullName -Force -Recurse -Attributes ReparsePoint)) {
        throw 'Unexpected temporary path or link'
    }
    Remove-Item -LiteralPath $base.FullName -Recurse -Force
}
