# Read the SDK location using the same precedence as this checkout's Android builds.
$sdk = $env:ANDROID_HOME
$properties = Join-Path $PSScriptRoot '../local.properties'
if (Test-Path -LiteralPath $properties) {
    $entry = Select-String -LiteralPath $properties -Pattern '^sdk\.dir\s*=\s*(.+)$' | Select-Object -First 1
    if ($entry) { $sdk = $entry.Matches[0].Groups[1].Value.Trim().Replace('\:', ':').Replace('\\', '\') }
}
if (!$sdk -or !(Test-Path -LiteralPath $sdk -PathType Container)) {
    throw 'Set sdk.dir in local.properties or ANDROID_HOME to the installed SDK.'
}
(Get-Item -LiteralPath $sdk).FullName
