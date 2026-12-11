param(
    [string]$SourcePath = "secrets\iris-persona\soul.md",
    [string]$RedactionPath = "secrets\iris-persona\redactions.txt",
    [string]$OutputPath = "app\src\main\assets\iris\persona.pack",
    [string]$KeyPath = "secrets\iris-persona\bootstrap.key.b64",
    [switch]$RotateKey
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot

function Resolve-ProjectPath([string]$Path) {
    if ([IO.Path]::IsPathRooted($Path)) {
        return [IO.Path]::GetFullPath($Path)
    }
    return [IO.Path]::GetFullPath((Join-Path $root $Path))
}

$source = Resolve-ProjectPath $SourcePath
$redactionFile = Resolve-ProjectPath $RedactionPath
$output = Resolve-ProjectPath $OutputPath
$keyFile = Resolve-ProjectPath $KeyPath
if (-not (Test-Path -LiteralPath $source)) {
    throw "Iris soul file was not found: $source"
}
if (-not (Test-Path -LiteralPath $redactionFile)) {
    throw "Iris redaction file was not found: $redactionFile"
}

New-Item -ItemType Directory -Path (Split-Path -Parent $keyFile) -Force | Out-Null
New-Item -ItemType Directory -Path (Split-Path -Parent $output) -Force | Out-Null

$key = if (-not $RotateKey -and (Test-Path -LiteralPath $keyFile)) {
    [Convert]::FromBase64String((Get-Content -LiteralPath $keyFile -Raw).Trim())
} else {
    $generated = New-Object byte[] 32
    [Security.Cryptography.RandomNumberGenerator]::Fill($generated)
    Set-Content -LiteralPath $keyFile -Value ([Convert]::ToBase64String($generated)) -Encoding ascii -NoNewline
    $generated
}
if ($key.Length -ne 32) {
    throw "Iris bootstrap key must contain exactly 32 bytes."
}

$redactions = @(
    Get-Content -LiteralPath $redactionFile |
        ForEach-Object { $_.Trim() } |
        Where-Object { $_ -and -not $_.StartsWith("#") }
)
if ($redactions.Count -eq 0) {
    throw "Iris redaction file is empty."
}
if ($redactions.Count -gt 256) {
    throw "Iris redaction file contains more than 256 entries."
}
if (@($redactions | Where-Object { $_.Length -gt 256 }).Count -gt 0) {
    throw "Iris redaction entries must contain at most 256 characters."
}
$soul = [IO.File]::ReadAllText($source, [Text.Encoding]::UTF8)
if ($soul.Length -lt 256 -or $soul.Length -gt 512 * 1024) {
    throw "Iris soul text has an invalid character length."
}
$payload = [ordered]@{
    version = 1
    soul = $soul
    redactions = $redactions
} | ConvertTo-Json -Depth 4 -Compress
$plain = [Text.Encoding]::UTF8.GetBytes($payload)
if ($plain.Length -lt 256 -or $plain.Length -gt 512 * 1024) {
    throw "Iris soul file has an invalid size."
}
$nonce = New-Object byte[] 12
[Security.Cryptography.RandomNumberGenerator]::Fill($nonce)
$ciphertext = New-Object byte[] $plain.Length
$tag = New-Object byte[] 16
$aes = [Security.Cryptography.AesGcm]::new($key, 16)
try {
    $aes.Encrypt($nonce, $plain, $ciphertext, $tag)
} finally {
    $aes.Dispose()
}

$stream = [IO.File]::Open($output, [IO.FileMode]::Create, [IO.FileAccess]::Write, [IO.FileShare]::None)
try {
    $stream.Write([Text.Encoding]::ASCII.GetBytes("IRISPACK"), 0, 8)
    $stream.WriteByte(1)
    $stream.Write($nonce, 0, $nonce.Length)
    $length = [BitConverter]::GetBytes([uint32]$ciphertext.Length)
    if ([BitConverter]::IsLittleEndian) { [Array]::Reverse($length) }
    $stream.Write($length, 0, $length.Length)
    $stream.Write($ciphertext, 0, $ciphertext.Length)
    $stream.Write($tag, 0, $tag.Length)
} finally {
    $stream.Dispose()
}

$hash = (Get-FileHash -LiteralPath $output -Algorithm SHA256).Hash.ToLowerInvariant()
Write-Host "Iris persona pack: $output"
Write-Host "Size: $((Get-Item -LiteralPath $output).Length) bytes"
Write-Host "SHA-256: $hash"
