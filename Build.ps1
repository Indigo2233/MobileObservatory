param(
    [switch]$Clean,
    [switch]$NonCommercial,
    [switch]$Release,
    [switch]$ShowSequence,
    [switch]$HideSequence,
    [switch]$EmulatorTest,
    [switch]$PhoneSequenceTest,
    [switch]$PerformanceTest,
    [switch]$SkipLint,
    [string]$BuildId,
    [string]$IrisPersonaUrl,
    [string]$InstallerDirectory = "bin\Installer"
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
if ($PerformanceTest -and ($Release -or $ShowSequence -or $EmulatorTest -or $PhoneSequenceTest)) {
    throw "PerformanceTest builds a separate non-debuggable arm64 installer."
}
if ($PhoneSequenceTest -and ($EmulatorTest -or $Release -or $HideSequence)) {
    throw "PhoneSequenceTest requires an arm64 debug build with the sequence enabled."
}
if ($ShowSequence -and $HideSequence) {
    throw "Use either -ShowSequence or -HideSequence."
}
if ($ShowSequence -and $Release) {
    throw "Sequence acceptance builds use the debug variant. Omit -Release."
}
if ($EmulatorTest -and $Release) {
    throw "EmulatorTest is restricted to debug builds."
}
if ($EmulatorTest -and $HideSequence) {
    throw "EmulatorTest requires the sequence UI."
}
# The advanced sequencer is hidden by default; opt in for development builds.
$sequenceEnabled = $ShowSequence.IsPresent -or $EmulatorTest.IsPresent -or $PhoneSequenceTest.IsPresent
$buildType = if ($Release) { "release" } elseif ($PerformanceTest) { "performance" } else { "debug" }
$gradleTask = if ($Release) { "assembleRelease" } elseif ($PerformanceTest) { "assemblePerformance" } else { "assembleDebug" }
$apk = Join-Path $root "app\build\outputs\apk\$buildType\app-$buildType.apk"
$rotationApk = Join-Path $root "app\build\outputs\apk\$buildType\app-$buildType-rotation-signed.apk"
$apkMetadata = Join-Path $root "app\build\outputs\apk\$buildType\output-metadata.json"
$installerPath = if ([IO.Path]::IsPathRooted($InstallerDirectory)) { $InstallerDirectory } else { Join-Path $root $InstallerDirectory }
$apkStem = if ($EmulatorTest) { "IndigoObservatory_emulator_test" } elseif ($PhoneSequenceTest) { "IndigoObservatory_sequence_phone" } elseif ($PerformanceTest) { "IndigoObservatory_performance" } else { "IndigoObservatory_android" }
$apkOut = Join-Path $installerPath "$apkStem.apk"
$previousIrisPersonaBootstrapKey = $env:IRIS_PERSONA_BOOTSTRAP_KEY
$irisPersonaKeyFile = Join-Path $root "secrets\iris-persona\bootstrap.key.b64"
$irisPersonaPackFile = Join-Path $root "app\src\main\assets\iris\persona.pack"
$irisPersonaRemoteEnabled = -not [string]::IsNullOrWhiteSpace($IrisPersonaUrl)
$irisPersonaKeyFileExists = Test-Path -LiteralPath $irisPersonaKeyFile
$irisPersonaLocalEnabled = -not $irisPersonaRemoteEnabled -and
    ($irisPersonaKeyFileExists -or -not [string]::IsNullOrWhiteSpace($previousIrisPersonaBootstrapKey))
if ($irisPersonaLocalEnabled) {
    if (-not (Test-Path -LiteralPath $irisPersonaPackFile)) {
        throw "The encrypted Iris persona key exists while persona.pack is missing."
    }
    if ($irisPersonaKeyFileExists) {
        $env:IRIS_PERSONA_BOOTSTRAP_KEY = (Get-Content -LiteralPath $irisPersonaKeyFile -Raw).Trim()
    }
} elseif ($irisPersonaRemoteEnabled) {
    Remove-Item Env:IRIS_PERSONA_BOOTSTRAP_KEY -ErrorAction SilentlyContinue
}

function Test-ValidApkArchive {
    param([Parameter(Mandatory = $true)][string]$Path)

    if (-not (Test-Path -LiteralPath $Path)) {
        return $false
    }
    $item = Get-Item -LiteralPath $Path
    if ($item.Length -lt 4) {
        return $false
    }
    $stream = [System.IO.File]::OpenRead($Path)
    try {
        $signature = New-Object byte[] 4
        if ($stream.Read($signature, 0, 4) -ne 4) {
            return $false
        }
        return $signature[0] -eq 0x50 -and
            $signature[1] -eq 0x4b -and
            $signature[2] -eq 0x03 -and
            $signature[3] -eq 0x04
    }
    finally {
        $stream.Dispose()
    }
}

function Get-AndroidSdkRoot {
    foreach ($candidate in @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT)) {
        if (-not [string]::IsNullOrWhiteSpace($candidate) -and
            (Test-Path -LiteralPath $candidate)) {
            return $candidate
        }
    }

    $localProperties = Join-Path $root "local.properties"
    if (Test-Path -LiteralPath $localProperties) {
        $sdkLine = Get-Content -LiteralPath $localProperties |
            Where-Object { $_ -match '^sdk\.dir=' } |
            Select-Object -First 1
        if ($sdkLine) {
            $candidate = ($sdkLine -replace '^sdk\.dir=', '') -replace '\\:', ':'
            $candidate = $candidate -replace '\\\\', '\'
            if (Test-Path -LiteralPath $candidate) {
                return $candidate
            }
        }
    }

    throw "Android SDK path is unavailable. Set ANDROID_HOME or ANDROID_SDK_ROOT."
}

Push-Location $root
try {
    & "$root\scripts\Apply-LibusbAndroidFdPatch.ps1" -RepoRoot $root
    if ($LASTEXITCODE -ne 0) {
        throw "Failed to apply libusb Android FD patch."
    }

    $commit = (& git -C $root rev-parse HEAD).Trim()
    if ($LASTEXITCODE -ne 0) {
        throw "Unable to resolve the source commit."
    }
    $sourceBranch = (& git -C $root branch --show-current).Trim()
    if ([string]::IsNullOrWhiteSpace($sourceBranch)) { $sourceBranch = "detached" }
    $branchLabel = $sourceBranch -replace '[^A-Za-z0-9._-]', '-'
    # Keep the default build id stable for unchanged sources so Kotlin and dex tasks
    # stay up to date. Pass -BuildId when a unique package identity is required.
    $buildIdentity = if (-not [string]::IsNullOrWhiteSpace($BuildId)) {
        $BuildId
    } else {
        $dirty = (& git -C $root status --porcelain --untracked-files=no).Trim()
        $dirtySuffix = if ($dirty) { "-dirty" } else { "" }
        "{0}-{1}{2}" -f $branchLabel, $commit.Substring(0, 12), $dirtySuffix
    }

    $gradleArgs = @()
    if ($Clean) {
        $gradleArgs += "clean"
    }
    $gradleArgs += $gradleTask
    if ($SkipLint) {
        $gradleArgs += @('-x', 'lintVitalRelease')
    }
    if ($NonCommercial) {
        $gradleArgs += "-PstellariumNonCommercial=true"
    }
    $gradleArgs += "-PsequenceEnabled=$($sequenceEnabled.ToString().ToLowerInvariant())"
    $gradleArgs += "-PemulatorTest=$($EmulatorTest.IsPresent.ToString().ToLowerInvariant())"
    if ($PhoneSequenceTest) { $gradleArgs += "-PphoneSequenceTest=true" }
    if ($PerformanceTest) { $gradleArgs += "-PperformanceTest=true" }
    if (-not [string]::IsNullOrWhiteSpace($IrisPersonaUrl)) {
        if (-not $IrisPersonaUrl.StartsWith("https://", [StringComparison]::OrdinalIgnoreCase)) {
            throw "IrisPersonaUrl must use HTTPS."
        }
        $gradleArgs += "-PirisPersonaUrl=$IrisPersonaUrl"
    }
    $gradleArgs += "-PobservatoryBuildId=$buildIdentity"

    & .\gradlew.bat @gradleArgs
    if ($LASTEXITCODE -ne 0) {
        throw "Android build failed with exit code $LASTEXITCODE."
    }
    if (-not (Test-ValidApkArchive -Path $apk)) {
        throw "Gradle output is not a valid APK archive: $apk"
    }
    if (-not (Test-Path -LiteralPath $apkMetadata)) {
        throw "Gradle APK metadata is missing: $apkMetadata"
    }

    $metadata = Get-Content -LiteralPath $apkMetadata -Raw | ConvertFrom-Json
    $apkElement = $metadata.elements | Select-Object -First 1
    if ($null -eq $apkElement -or
        $null -eq $apkElement.versionCode -or
        [string]::IsNullOrWhiteSpace([string]$apkElement.versionName)) {
        throw "Gradle APK metadata does not contain a version code and name: $apkMetadata"
    }
    $versionedApkOut = Join-Path $installerPath (
        "{0}_v{1}-build{2}.apk" -f
        $apkStem,
        $apkElement.versionName,
        $apkElement.versionCode
    )

    $signingCertificateSha256 = ""
    $legacySigningCertificateSha256 = ""
    $signingRotationMinSdkVersion = ""
    $artifactApk = $apk
    if ($Release) {
        $androidSdkRoot = Get-AndroidSdkRoot
        $apkSigner = Get-ChildItem -Path (Join-Path $androidSdkRoot "build-tools") `
            -File -Recurse |
            Where-Object { $_.Name -in @("apksigner", "apksigner.bat") } |
            Sort-Object FullName |
            Select-Object -Last 1
        if ($null -eq $apkSigner) {
            throw "apksigner was not found under $androidSdkRoot."
        }

        $rotationMinSdkVersion = 28
        Copy-Item -LiteralPath $apk -Destination $rotationApk -Force
        & "$root\scripts\Sign-RotatedRelease.ps1" `
            -ApkPath $rotationApk `
            -ApkSignerPath $apkSigner.FullName `
            -RotationMinSdkVersion $rotationMinSdkVersion
        if ($LASTEXITCODE -ne 0) {
            throw "Release APK signing-certificate rotation failed."
        }

        $signatureReport = & $apkSigner.FullName verify --print-certs `
            --min-sdk-version 28 --max-sdk-version 32 $rotationApk 2>&1
        if ($LASTEXITCODE -ne 0) {
            throw "Release APK signature verification failed for Android 9+: $signatureReport"
        }
        $legacySignatureReport = & $apkSigner.FullName verify --print-certs `
            --min-sdk-version 26 --max-sdk-version 27 $rotationApk 2>&1
        if ($LASTEXITCODE -ne 0) {
            throw "Release APK signature verification failed for Android 8: $legacySignatureReport"
        }

        $signatureText = $signatureReport -join [Environment]::NewLine
        $legacySignatureText = $legacySignatureReport -join [Environment]::NewLine
        $digestMatch = [regex]::Match(
            $signatureText,
            'certificate SHA-256 digest:\s*([0-9a-fA-F]{64})'
        )
        $legacyDigestMatch = [regex]::Match(
            $legacySignatureText,
            'certificate SHA-256 digest:\s*([0-9a-fA-F]{64})'
        )
        if (-not $digestMatch.Success -or -not $legacyDigestMatch.Success) {
            throw "Release APK signing certificate digests were not reported."
        }
        $signingCertificateSha256 = $digestMatch.Groups[1].Value.ToLowerInvariant()
        $legacySigningCertificateSha256 = $legacyDigestMatch.Groups[1].Value.ToLowerInvariant()
        $expectedLegacyDigest = "bc4b926780ae1826eb2b66c3c2bea99a546bac91f5bc9f6274547680cc86c374"
        $expectedSigningDigest = "46a82d0f1ba2989f42448b7ef9845a8283a9a2cb8e8938bb49a7bae3a27aaa3a"
        if ($legacySigningCertificateSha256 -ne $expectedLegacyDigest) {
            throw "Android 8 signer does not match the v1.0.6 certificate."
        }
        if ($signingCertificateSha256 -ne $expectedSigningDigest) {
            throw "Android 9+ signer does not match the maintainer certificate."
        }
        $artifactApk = $rotationApk
        $signingRotationMinSdkVersion = [string]$rotationMinSdkVersion
    }

    if (-not (Test-ValidApkArchive -Path $artifactApk)) {
        throw "Build artifact is not a valid APK archive: $artifactApk"
    }
    New-Item -ItemType Directory -Path (Split-Path $apkOut) -Force | Out-Null
    Copy-Item -LiteralPath $artifactApk -Destination $apkOut -Force
    Copy-Item -LiteralPath $artifactApk -Destination $versionedApkOut -Force
    if (-not (Test-ValidApkArchive -Path $apkOut)) {
        throw "Copied APK failed archive validation: $apkOut"
    }
    if (-not (Test-ValidApkArchive -Path $versionedApkOut)) {
        throw "Versioned APK failed archive validation: $versionedApkOut"
    }

    $sha256 = (Get-FileHash -LiteralPath $versionedApkOut -Algorithm SHA256).Hash.ToLowerInvariant()
    $checksumOut = "$versionedApkOut.sha256"
    Set-Content -LiteralPath $checksumOut -Encoding ascii -Value "$sha256  $([IO.Path]::GetFileName($versionedApkOut))"

    $buildInfoOut = [IO.Path]::ChangeExtension($versionedApkOut, ".build-info.txt")
    @(
        "application=Indigo Observatory"
        "variant=$buildType"
        "versionName=$($apkElement.versionName)"
        "versionCode=$($apkElement.versionCode)"
        "commit=$commit"
        "sourceBranch=$sourceBranch"
        "buildIdentity=$buildIdentity"
        "sha256=$sha256"
        "signingCertificateSha256=$signingCertificateSha256"
        "legacySigningCertificateSha256=$legacySigningCertificateSha256"
        "signingRotationMinSdkVersion=$signingRotationMinSdkVersion"
        "stellariumIncluded=$($NonCommercial.IsPresent)"
        "sequenceEnabled=$sequenceEnabled"
        "emulatorTest=$($EmulatorTest.IsPresent)"
        "irisPersonaEnabled=$(-not [string]::IsNullOrWhiteSpace($IrisPersonaUrl))"
        "irisPersonaLocalEnabled=$irisPersonaLocalEnabled"
        "applicationId=$($metadata.applicationId)"
        "abis=$(if ($EmulatorTest) { 'x86,x86_64' } else { 'arm64-v8a' })"
        "builtAtUtc=$([DateTime]::UtcNow.ToString('o'))"
    ) | Set-Content -LiteralPath $buildInfoOut -Encoding utf8

    Write-Host "Indigo Observatory APK: $versionedApkOut" -ForegroundColor Green
    Write-Host "Latest APK: $apkOut" -ForegroundColor Green
    Write-Host "SHA-256: $checksumOut" -ForegroundColor Green
    Write-Host "Build info: $buildInfoOut" -ForegroundColor Green
}
finally {
    if ($null -eq $previousIrisPersonaBootstrapKey) {
        Remove-Item Env:IRIS_PERSONA_BOOTSTRAP_KEY -ErrorAction SilentlyContinue
    } else {
        $env:IRIS_PERSONA_BOOTSTRAP_KEY = $previousIrisPersonaBootstrapKey
    }
    Pop-Location
}
