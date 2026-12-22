#Requires -Version 7.4
# Run only on a locally built ZIP. No machine settings or real user data are needed.
[CmdletBinding()]
param([Parameter(Mandatory)][string]$Package, [string]$ExpectedVersion, [switch]$InspectOnly,
    [hashtable]$InventoryReport)

$ErrorActionPreference = 'Stop'
if ($InspectOnly -and !$ExpectedVersion) { throw 'Inspection requires -ExpectedVersion' }
$archive = (Resolve-Path -LiteralPath $Package).Path
$parent = (New-Item -ItemType Directory -Force -Path (Join-Path $PSScriptRoot '../build/portable-tests')).FullName
$testPath = Join-Path $parent ('流光 自检 ' + [Guid]::NewGuid().ToString('N'))
$install = Join-Path $testPath 'FlowLight'
$outside = Join-Path $testPath 'outside'
$directory = New-Item -Path $testPath -ItemType Directory
$environment = @{ JAVA_HOME = $null; PATH = "$env:SystemRoot\System32;$env:SystemRoot" }

function Invoke-PortableCheck([int]$Expected, [string]$Folder = $install) {
    # Detect even short-lived files in the isolated working directory and profile.
    $watcher = [IO.FileSystemWatcher]::new($outside)
    $watcher.IncludeSubdirectories = $true
    $watcher.NotifyFilter = [IO.NotifyFilters]'FileName,DirectoryName,LastWrite'
    $watcher.EnableRaisingEvents = $true
    $watchId = 'FlowLightOutside-' + [Guid]::NewGuid().ToString('N')
    Register-ObjectEvent $watcher Created -SourceIdentifier $watchId | Out-Null
    try {
        $process = Start-Process -FilePath (Join-Path $Folder 'FlowLight.exe') -ArgumentList '--check-ui' -PassThru `
        -WindowStyle Hidden -WorkingDirectory $outside -Environment $environment
        if (!$process.WaitForExit(60000)) { throw 'FlowLight check did not exit' }
        if ($process.ExitCode -ne $Expected) { throw "Expected $Expected but received $($process.ExitCode)" }
        if ((Get-Event -SourceIdentifier $watchId -ErrorAction SilentlyContinue) -or
            (Get-ChildItem -LiteralPath $outside -File -Force -Recurse)) { throw 'Unexpected external file' }
    } finally {
        Unregister-Event -SourceIdentifier $watchId
        Remove-Event -SourceIdentifier $watchId -ErrorAction SilentlyContinue
        $watcher.Dispose()
    }
}

try {
    $zip = [IO.Compression.ZipFile]::OpenRead($archive)
    try {
        $entries = @($zip.Entries.FullName)
        if (!$entries.Count -or $entries -match '/data/|\.dpapi$|\.tmp$|\.log$|\.jks$|\.keystore$|(^|/)\.\.(/|$)|[:\\]' -or
            $entries -notmatch '^FlowLight/' -or (@($entries | Sort-Object -Unique).Count -ne $entries.Count)) {
            throw 'Unexpected ZIP contents'
        }
    } finally { $zip.Dispose() }
    [IO.Compression.ZipFile]::ExtractToDirectory($archive, $testPath)
    if ($ExpectedVersion) {
        $project = (Resolve-Path -LiteralPath "$PSScriptRoot/..").Path
        $config = Get-Content -LiteralPath "$install/bin/app/FlowLight.cfg"
        foreach ($option in @("-Dflowlight.version=$ExpectedVersion", '-Duser.home=$APPDIR/../../data',
            '-Djava.io.tmpdir=$APPDIR/../../data/temp', '-Dskiko.data.path=$APPDIR/../../data/cache',
            '-XX:ErrorFile=$APPDIR/../../data/logs/hs_err_pid%p.log', '-XX:-UsePerfData')) {
            if ("java-options=$option" -cnotin $config) { throw "Missing launcher option $option" }
        }
        $runtime = Get-Content -LiteralPath "$install/bin/runtime/release"
        if (!($runtime -match '^JAVA_VERSION="25[."]') -or
            !(Test-Path -LiteralPath "$install/bin/runtime/legal/java.base/LICENSE")) {
            throw 'Expected JDK 25 runtime and legal files'
        }
        foreach ($module in 'java.base','java.desktop','jdk.crypto.ec','jdk.unsupported','java.naming') {
            if (!($runtime -match ('^MODULES=.*[ "]{0}[ "]' -f [regex]::Escape($module)))) {
                throw "Missing runtime module $module"
            }
        }
        foreach ($file in 'FlowLight.exe','flowlight.dll','bin/FlowLight.exe','bin/app/skiko-windows-x64.dll',
                'bin/runtime/bin/server/jvm.dll') {
            if ($file -in 'FlowLight.exe','flowlight.dll') {
                & "$PSScriptRoot/Assert-NoBuildPath.ps1" -Bytes ([IO.File]::ReadAllBytes("$install/$file")) -Name $file
            }
            $reader = [IO.BinaryReader]::new([IO.File]::OpenRead("$install/$file"))
            try {
                $reader.BaseStream.Position = 0x3c
                $reader.BaseStream.Position = $reader.ReadUInt32()
                if ($reader.ReadUInt32() -ne 0x4550 -or $reader.ReadUInt16() -ne 0x8664) {
                    throw "Not a Windows x64 binary: $file"
                }
            } finally { $reader.Dispose() }
        }
        foreach ($file in 'LICENSE','distribution/common/licenses/Apache-2.0.txt',
            'distribution/common/licenses/BouncyCastle.md','distribution/common/licenses/THIRD-PARTY.md',
            'distribution/desktop/licenses/Skia.txt','distribution/desktop/licenses/ICU-78.txt',
            'distribution/desktop/licenses/Skiko-NOTICES.txt','distribution/desktop/licenses/Windows.md') {
            $relative = $file -replace '^distribution/[^/]+/', ''
            if ((Get-FileHash -LiteralPath "$install/$relative").Hash -ne (Get-FileHash -LiteralPath "$project/$file").Hash) {
                throw "Missing or stale license file $relative"
            }
        }
        $inventory = & "$PSScriptRoot/Test-WindowsInventory.ps1" -Install $install
        if ($null -ne $InventoryReport) {
            foreach ($key in $inventory.Keys) { $InventoryReport[$key] = $inventory[$key] }
        }
        "Verified x64 binaries, $($inventory.externalJars) external JARs, $($inventory.skikoPayloads) Skiko files, $($inventory.runtimeModules) JDK modules, legal files and portable paths for $ExpectedVersion"
    }
    if ($InspectOnly) { return }
    foreach ($name in 'TEMP','TMP','APPDATA','LOCALAPPDATA','USERPROFILE','HOME') {
        $environment[$name] = (New-Item -ItemType Directory -Path (Join-Path $outside $name)).FullName
    }

    # Only the isolated child inherits these test flags. The launcher must remove them before the JVM starts.
    $environment['_JAVA_OPTIONS'] = '-Duser.home=unexpected'
    $environment['JAVA_TOOL_OPTIONS'] = '-Dflowlight.injected=true'
    $environment['JDK_JAVA_OPTIONS'] = '-Dskiko.data.path=unexpected'

    $partial = (New-Item -ItemType Directory -Path "$testPath/incomplete").FullName
    Copy-Item -LiteralPath "$install/FlowLight.exe" -Destination $partial
    Invoke-PortableCheck 2 $partial
    if (Test-Path -LiteralPath "$partial/data") { throw 'Incomplete package created a data directory' }
    'Incomplete package rejected before creating data'

    $data = (New-Item -ItemType Directory -Path "$install/data").FullName
    $target = (New-Item -ItemType Directory -Path "$outside/redirect").FullName
    $junction = New-Item -ItemType Junction -Path "$data/config" -Target $target
    try {
        Invoke-PortableCheck 3
        'Redirected config rejected before JVM startup'
    } finally {
        $link = Get-Item -LiteralPath $junction.FullName -Force
        if ($link.LinkType -ne 'Junction' -or $link.Parent.FullName -ne $data -or $link.Name -ne 'config' -or
            $link.LinkTarget -ne $target) { throw 'Unexpected test junction' }
        [IO.Directory]::Delete($link.FullName)
    }

    # Apply a deny rule only to this disposable package's empty config folder.
    $config = (New-Item -ItemType Directory -Path (Join-Path $install 'data/config')).FullName
    $original = Get-Acl -LiteralPath $config
    $restricted = Get-Acl -LiteralPath $config
    $restricted.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new(
        [Security.Principal.WindowsIdentity]::GetCurrent().User, 'CreateFiles', 'Deny'))
    try {
        Set-Acl -LiteralPath $config -AclObject $restricted
        Invoke-PortableCheck 3
        'Non-writable config rejected before JVM startup'
    } finally { Set-Acl -LiteralPath $config -AclObject $original }

    foreach ($run in 1,2) {
        Invoke-PortableCheck 0
        $expected = @('data/temp/preview-940.png','data/temp/preview-light.png')
        $files = @(Get-ChildItem -LiteralPath $install -Recurse -Force -File | ForEach-Object {
            [IO.Path]::GetRelativePath($install, $_.FullName).Replace('\','/')
        })
        foreach ($file in $files) {
            if ("FlowLight/$file" -notin $entries -and $file -notin $expected) { throw "Unexpected file $file" }
        }
        foreach ($item in $expected) { if ($item -notin $files) { throw 'Missing preview' } }
        "Pass $run. Both previews present. No extra files in package or test profile."
    }

    # Negative controls only touch the temporary copy, after its last execution.
    if ($ExpectedVersion) {
        $extra = "$install/bin/app/unexpected.jar"
        [IO.File]::WriteAllBytes($extra, [byte[]](1,2,3))
        try {
            & "$PSScriptRoot/Test-WindowsInventory.ps1" -Install $install | Out-Null
            throw 'Unlisted JAR accepted'
        } catch {
            if ($_.Exception.Message -ne 'Unlisted jar unexpected.jar') { throw }
        } finally { [IO.File]::Delete($extra) }
        $dataFile = "$install/bin/app/icudtl.dat"
        [IO.File]::AppendAllText($dataFile, 'test')
        try {
            & "$PSScriptRoot/Test-WindowsInventory.ps1" -Install $install | Out-Null
            throw 'Modified data accepted'
        } catch {
            if ($_.Exception.Message -ne 'Unrecognized or modified payload icudtl.dat') { throw }
        }
        'Rejected an unlisted JAR and a modified Skiko data file'
    }
} finally {
    $base = Get-Item -LiteralPath $testPath -Force
    if ($base.FullName -ne $directory.FullName -or $base.Parent.FullName -ne $parent -or
        $base.Name -notmatch '^流光 自检 [a-f0-9]{32}$' -or $base.LinkType -or $base.Parent.LinkType -or
        (Get-ChildItem -LiteralPath $base.FullName -Recurse -Force -Attributes ReparsePoint)) {
        throw 'Unexpected temporary path or link'
    }
    Remove-Item -LiteralPath $base.FullName -Force -Recurse
    if (Test-Path -LiteralPath $testPath) { throw 'Disposable copy not removed' }
    'Temporary package removed'
}
