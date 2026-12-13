# The key that signs LuvBox for Android.
#
# Android accepts an update only when it is signed with the key the installed
# app was signed with, and that key cannot be swapped later the way the desktop
# program's can. Losing it means no update can reach a phone that has the app.
#
# It lives in this Windows account's certificate store (Current User, Personal)
# under one fixed name. Nothing here writes the private part in the clear: the
# only way out is -Export, which makes a backup locked with a passphrase typed
# at the keyboard, and it refuses to run where nobody can type.
#
#   -Create          make the key if this account has none, then print its mark
#   -Check           print the key's mark (the SHA-256 of its certificate)
#   -Export <file>   back the key up into <file>; asks for a passphrase
#   -Verify <file>   read a backup back and print the mark of the key inside
#   -Import <file>   put a backed-up key into this account (another PC)
#   -Delete          remove a key made for a test; refused for the release key
param(
    [switch]$Create,
    [switch]$Check,
    [string]$Export = '',
    [string]$Verify = '',
    [string]$Import = '',
    [switch]$Delete,
    [string]$Name = 'LuvBoxAndroidSigning'
)
$ErrorActionPreference = 'Stop'

$ReleaseName = 'LuvBoxAndroidSigning'
$TestPrefix = 'LuvBoxAndroidSigningTest-'
if ($Name -ne $ReleaseName -and -not $Name.StartsWith($TestPrefix)) {
    throw "Unexpected key name: $Name"
}
$Store = 'Cert:\CurrentUser\My'

function Find-Key {
    return @(Get-ChildItem $Store | Where-Object { $_.FriendlyName -eq $Name -and $_.HasPrivateKey })
}

function Mark($certificate) {
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        return (($sha.ComputeHash($certificate.RawData) | ForEach-Object { $_.ToString('x2') }) -join '')
    } finally {
        $sha.Dispose()
    }
}

function Open-Key {
    $found = Find-Key
    if ($found.Count -eq 0) {
        throw "This Windows account has no key named $Name. Create it once with: android\release_key.ps1 -Create"
    }
    if ($found.Count -gt 1) {
        throw "This Windows account has $($found.Count) keys named $Name; exactly one is expected."
    }
    return $found[0]
}

function Read-Passphrase([string]$prompt) {
    if (-not [Environment]::UserInteractive -or [Console]::IsInputRedirected) {
        throw 'A passphrase can only be typed at the keyboard. Run this in a terminal window.'
    }
    return Read-Host -Prompt $prompt -AsSecureString
}

function Same-Secret($first, $second) {
    $a = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($first)
    $b = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($second)
    try {
        return [Runtime.InteropServices.Marshal]::PtrToStringBSTR($a) -ceq [Runtime.InteropServices.Marshal]::PtrToStringBSTR($b)
    } finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($a)
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($b)
    }
}

if ($Create) {
    if ((Find-Key).Count -eq 0) {
        # Exportable so that the owner can make a locked backup; fifty years because
        # the key has to outlive every version that will ever be installed.
        New-SelfSignedCertificate -Subject "CN=$Name" -FriendlyName $Name -CertStoreLocation $Store `
            -KeyAlgorithm RSA -KeyLength 3072 -HashAlgorithm SHA256 -KeyExportPolicy Exportable `
            -KeyUsage DigitalSignature -NotAfter (Get-Date).AddYears(50) `
            -Provider 'Microsoft Software Key Storage Provider' | Out-Null
    }
    Write-Output (Mark (Open-Key))
    exit 0
}

if ($Check) {
    Write-Output (Mark (Open-Key))
    exit 0
}

if ($Export) {
    $key = Open-Key
    $target = [System.IO.Path]::GetFullPath($Export)
    $project = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
    if ($target.StartsWith($project, [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Keep the backup outside the project folder.'
    }
    if (Test-Path -LiteralPath $target) { throw "There is already a file at $target." }
    $first = Read-Passphrase 'Passphrase for the backup'
    if ($first.Length -lt 12) { throw 'Use a passphrase of at least 12 characters.' }
    $second = Read-Passphrase 'The same passphrase again'
    if (-not (Same-Secret $first $second)) { throw 'The two passphrases differ.' }
    Export-PfxCertificate -Cert $key -FilePath $target -Password $first `
        -CryptoAlgorithmOption AES256_SHA256 | Out-Null
    $inside = New-Object System.Security.Cryptography.X509Certificates.X509Certificate2(
        $target, $first, [System.Security.Cryptography.X509Certificates.X509KeyStorageFlags]::EphemeralKeySet)
    try {
        if ((Mark $inside) -ne (Mark $key) -or -not $inside.HasPrivateKey) { throw 'The backup does not read back.' }
    } finally {
        $inside.Dispose()
    }
    Write-Output "Backup written and read back: $target"
    Write-Output "Key mark: $(Mark $key)"
    exit 0
}

if ($Verify) {
    $source = (Resolve-Path -LiteralPath $Verify).Path
    $secret = Read-Passphrase 'Passphrase of the backup'
    $inside = New-Object System.Security.Cryptography.X509Certificates.X509Certificate2(
        $source, $secret, [System.Security.Cryptography.X509Certificates.X509KeyStorageFlags]::EphemeralKeySet)
    try {
        if (-not $inside.HasPrivateKey) { throw 'This file holds no private key.' }
        Write-Output "Key mark: $(Mark $inside)"
    } finally {
        $inside.Dispose()
    }
    exit 0
}

if ($Import) {
    if ((Find-Key).Count -ne 0) { throw "This Windows account already has a key named $Name." }
    $source = (Resolve-Path -LiteralPath $Import).Path
    $secret = Read-Passphrase 'Passphrase of the backup'
    $added = Import-PfxCertificate -FilePath $source -CertStoreLocation $Store -Password $secret -Exportable
    $added.FriendlyName = $Name
    Write-Output "Key mark: $(Mark (Open-Key))"
    exit 0
}

if ($Delete) {
    if (-not $Name.StartsWith($TestPrefix)) {
        throw 'Only a key made for a test can be removed here.'
    }
    foreach ($certificate in Find-Key) {
        $rsa = [System.Security.Cryptography.X509Certificates.RSACertificateExtensions]::GetRSAPrivateKey($certificate)
        if ($rsa -is [System.Security.Cryptography.RSACng]) { $rsa.Key.Delete() }
        Remove-Item -LiteralPath (Join-Path $Store $certificate.Thumbprint) -Force
    }
    exit 0
}

throw 'Use -Create, -Check, -Export <file>, -Verify <file>, -Import <file> or -Delete.'
