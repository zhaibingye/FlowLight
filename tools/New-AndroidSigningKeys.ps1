#Requires -Version 7.4
# One-time Windows setup. Keep the two update identities separate and outside source control.
[CmdletBinding()]
param()
$ErrorActionPreference = 'Stop'
if (!$IsWindows) { throw 'Windows DPAPI is required for local password storage.' }
& "$PSScriptRoot/Use-FlowLight.ps1" | Out-Null
$dir = Join-Path $HOME 'develop/FlowLight/signing'
if (Test-Path -LiteralPath $dir) { throw 'Signing directory already exists. No keys were replaced.' }
$account = [Security.Principal.WindowsIdentity]::GetCurrent().User
$acl = [Security.AccessControl.DirectorySecurity]::new()
$acl.SetAccessRuleProtection($true,$false)
$acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new(
    $account,'FullControl','ContainerInherit,ObjectInherit','None','Allow'))
[IO.FileSystemAclExtensions]::Create([IO.DirectoryInfo]::new($dir),$acl)
$keytool = "$env:JAVA_HOME/bin/keytool.exe"
foreach ($id in 'receiver','sender') {
    $store = Join-Path $dir "$id.p12"
    $secret = Join-Path $dir "$id.dpapi"
    $alias = "flowlight-$id"
    try {
        $env:FLOWLIGHT_KEY_PASS = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(36))
        $protected = ConvertTo-SecureString $env:FLOWLIGHT_KEY_PASS -AsPlainText -Force | ConvertFrom-SecureString
        Set-Content -LiteralPath $secret -Value $protected -Encoding ascii -NoNewline
        & $keytool -genkeypair -alias $alias -keystore $store -storetype PKCS12 -storepass:env FLOWLIGHT_KEY_PASS -keyalg RSA -keysize 3072 -sigalg SHA256withRSA -validity 14610 -dname "CN=FlowLight $id, O=FlowLight"
        if ($LASTEXITCODE) { throw "Generation failed for $id" }
        $password = Get-Content -LiteralPath $secret -Raw | ConvertTo-SecureString
        $env:FLOWLIGHT_KEY_PASS = [Net.NetworkCredential]::new('', $password).Password
        & $keytool -list -alias $alias -keystore $store -storetype PKCS12 -storepass:env FLOWLIGHT_KEY_PASS | Out-Null
        if ($LASTEXITCODE) { throw "Cannot reopen $id" }
        "Created and reopened the $id signing identity"
    } finally {
        $env:FLOWLIGHT_KEY_PASS = $null
        if ($password) { $password.Dispose() }
    }
}
