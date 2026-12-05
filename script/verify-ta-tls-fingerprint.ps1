#requires -Version 5.1
<#
.SYNOPSIS
    Read the TA-side HTTPS certificate SHA-256 fingerprint (stage 0.5 evidence; no secrets written).

.DESCRIPTION
    Opens a TLS connection, reads the peer leaf certificate (DER), and prints its SHA-256 fingerprint.
    Optionally compares against an expected value (64 hex chars, colons allowed). Exit code 1 on mismatch.

    Note: .NET SslStream only exposes the leaf certificate. For the intermediate chain use
    openssl s_client -showcerts and hash each certificate (see doc section 1.1 B).

.PARAMETER HostName
    TA host name.

.PARAMETER Port
    TCP port, default 443.

.PARAMETER ExpectedSha256
    Expected fingerprint, case-insensitive, colons ignored.

.PARAMETER SniName
    SNI name, defaults to HostName.

.EXAMPLE
    pwsh -File script/verify-ta-tls-fingerprint.ps1 -HostName ta.example.com

.EXAMPLE
    pwsh -File script/verify-ta-tls-fingerprint.ps1 -HostName ta.example.com -ExpectedSha256 $env:QPF_TA_TLS_SHA256

.NOTES
    Evidence only. Does not validate chain/expiry; the runtime trust store does that.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$HostName,
    [int]$Port = 443,
    [string]$SniName,
    [string]$ExpectedSha256
)

$ErrorActionPreference = 'Stop'

if (-not $SniName) { $SniName = $HostName }

function Format-Fingerprint {
    param([byte[]]$Bytes)
    (($Bytes | ForEach-Object { $_.ToString('X2') }) -join ':')
}

function Normalize-Fingerprint {
    param([string]$Value)
    ($Value -replace '[:\s]', '').ToUpperInvariant()
}

Write-Host "target=$HostName`:$Port sni=$SniName"

$certificate = $null
$tcp = $null
$ssl = $null
try {
    $tcp = New-Object System.Net.Sockets.TcpClient
    $tcp.Connect($HostName, $Port)

    $callback = [System.Net.Security.RemoteCertificateValidationCallback] { param($s, $c, $ch, $e) return $true }
    $ssl = New-Object System.Net.Security.SslStream($tcp.GetStream(), $false, $callback)
    $ssl.AuthenticateAsClient($SniName)

    if (-not $ssl.RemoteCertificate) {
        throw 'peer returned no certificate (not a TLS endpoint?)'
    }

    $certificate = New-Object System.Security.Cryptography.X509Certificates.X509Certificate2($ssl.RemoteCertificate)
    $der = $certificate.GetRawCertData()
    $sha256 = [System.Security.Cryptography.SHA256]::Create().ComputeHash($der)
    $hex = -join ($sha256 | ForEach-Object { $_.ToString('x2') })

    Write-Host ('subject     : ' + $certificate.Subject)
    Write-Host ('issuer      : ' + $certificate.Issuer)
    Write-Host ('notBefore   : ' + $certificate.NotBefore.ToUniversalTime().ToString('u'))
    Write-Host ('notAfter    : ' + $certificate.NotAfter.ToUniversalTime().ToString('u'))
    Write-Host ('sha256      : ' + (Format-Fingerprint $sha256))
    Write-Host ('sha256_plain: ' + $hex.ToUpperInvariant())

    if ($ExpectedSha256) {
        $expected = Normalize-Fingerprint $ExpectedSha256
        $actual = $hex.ToUpperInvariant()
        if ($expected -eq $actual) {
            Write-Host 'MATCH=true'
        } else {
            Write-Host "MATCH=false expected=$expected"
            exit 1
        }
    }
}
finally {
    if ($ssl) { $ssl.Dispose() }
    if ($tcp) { $tcp.Dispose() }
    if ($certificate) { $certificate.Dispose() }
}