#Requires -Version 7.4
# Check our own native outputs. Never echo a path recovered from the executable.
[CmdletBinding()]
param([Parameter(Mandatory)][byte[]]$Bytes, [Parameter(Mandatory)][string]$Name)
$root = (Resolve-Path -LiteralPath "$PSScriptRoot/..").Path
$prefixes = @($HOME, $root) | ForEach-Object { $_.Replace('\','/').TrimEnd('/') + '/' }
function Assert-Clean([string]$Text) {
    $normalized = $Text.Replace('\','/')
    foreach ($prefix in $prefixes) {
        if ($normalized.Contains($prefix,[StringComparison]::OrdinalIgnoreCase)) {
            throw "Local build path in $Name. Recompile from an empty build directory."
        }
    }
    if ($normalized -match '/(Users|home)/[^/\x00]+/' -or
        $normalized -match '/ffmpeg-[0-9.]+/lib(avcodec|avutil|swscale)/') {
        throw "Absolute source path in $Name. Recompile from an empty build directory."
    }
}
Assert-Clean ([Text.Encoding]::UTF8.GetString($Bytes))
if ($Name -match '\.(exe|dll)$') {
    Assert-Clean ([Text.Encoding]::Unicode.GetString($Bytes))
}
