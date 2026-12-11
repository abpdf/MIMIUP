param(
    [string]$Sdk = $(if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } elseif ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }),
    [string]$JavaHome = $(if ($env:JAVA_HOME) { $env:JAVA_HOME } else { "$env:ProgramFiles\Android\Android Studio\jbr" }),
    [string]$Keystore,
    [string]$KeyAlias = 'mimiup'
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem

function Invoke-BuildTool {
    param([string]$Tool, [string[]]$ToolArguments)
    & $Tool @ToolArguments
    if ($LASTEXITCODE -ne 0) {
        throw "$(Split-Path -Leaf $Tool) exited with code $LASTEXITCODE."
    }
}

$platform = Get-ChildItem -LiteralPath (Join-Path $Sdk 'platforms') -Directory |
    Where-Object { $_.Name -match '^android-\d+(\.\d+)?$' } |
    Sort-Object { [version](($_.Name -replace 'android-', '') + $(if ($_.Name -notmatch '\.') { '.0' })) } -Descending |
    Select-Object -First 1
$buildTools = Get-ChildItem -LiteralPath (Join-Path $Sdk 'build-tools') -Directory |
    Where-Object { $_.Name -match '^\d+\.\d+\.\d+$' } |
    Sort-Object { [version]$_.Name } -Descending |
    Select-Object -First 1
if (!$platform -or [double]($platform.Name -replace 'android-', '') -lt 34 -or !$buildTools) {
    throw 'Install Android SDK Platform 34 or later and a recent Android SDK Build-Tools package.'
}
$androidJar = Join-Path $platform.FullName 'android.jar'
$javac = Join-Path $JavaHome 'bin\javac.exe'
if (!(Test-Path -LiteralPath $javac -PathType Leaf)) {
    throw 'Set -JavaHome or JAVA_HOME to a JDK 17+ installation.'
}

$temporaryRoot = [IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\')
$temporary = Join-Path $temporaryRoot ('mimiup-build-' + [guid]::NewGuid())
$previousJavaHome = $env:JAVA_HOME
$env:JAVA_HOME = $JavaHome
New-Item -ItemType Directory -Path $temporary | Out-Null
try {
    $source = Join-Path $PSScriptRoot 'app\src\main'
    $manifest = Join-Path $source 'AndroidManifest.xml'
    $version = ([xml](Get-Content -LiteralPath $manifest -Raw)).manifest.GetAttribute('versionName', 'http://schemas.android.com/apk/res/android')
    $aapt = Join-Path $buildTools.FullName 'aapt2.exe'
    $zipalign = Join-Path $buildTools.FullName 'zipalign.exe'
    $signer = Join-Path $buildTools.FullName 'apksigner.bat'
    $d8 = Join-Path $buildTools.FullName 'd8.bat'
    $compiled = Join-Path $temporary 'resources.zip'
    $linked = Join-Path $temporary 'linked.apk'
    $aligned = Join-Path $temporary 'aligned.apk'
    $signed = Join-Path $temporary 'signed.apk'
    $generated = Join-Path $temporary 'generated'
    $classes = Join-Path $temporary 'classes'
    $dex = Join-Path $temporary 'dex'
    New-Item -ItemType Directory -Path $generated,$classes,$dex | Out-Null

    Invoke-BuildTool $aapt @('compile', '--dir', (Join-Path $source 'res'), '-o', $compiled)
    Invoke-BuildTool $aapt @('link', '-I', $androidJar, '--manifest', $manifest,
        '--java', $generated, '-A', (Join-Path $source 'assets'), '-o', $linked, $compiled)
    $javaFiles = @(Get-ChildItem -Recurse -Filter '*.java' -File -LiteralPath (Join-Path $source 'java'),$generated)
    Invoke-BuildTool $javac (@('--release', '8', '-Xlint:-options', '-encoding', 'UTF-8', '-classpath', $androidJar,
        '-d', $classes) + $javaFiles.FullName)

    $classArchive = Join-Path $temporary 'classes.jar'
    [IO.Compression.ZipFile]::CreateFromDirectory($classes, $classArchive)
    Invoke-BuildTool $d8 @('--release', '--min-api', '27', '--lib', $androidJar, '--output', $dex, $classArchive)
    $archive = [IO.Compression.ZipFile]::Open($linked, [IO.Compression.ZipArchiveMode]::Update)
    try {
        foreach ($file in (Get-ChildItem -LiteralPath $dex -Filter '*.dex' -File)) {
            [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, $file.FullName, $file.Name) | Out-Null
        }
    } finally {
        $archive.Dispose()
    }
    Invoke-BuildTool $zipalign @('-f', '4', $linked, $aligned)

    if ($Keystore) {
        if (!$env:MIMIUP_STORE_PASSWORD) {
            throw 'Set MIMIUP_STORE_PASSWORD in the build shell to unlock the signing key.'
        }
        $signingPassword = 'env:MIMIUP_STORE_PASSWORD'
    } else {
        $KeyAlias = 'androiddebugkey'
        $Keystore = Join-Path $env:USERPROFILE '.android\mimiup-debug.p12'
        $signingPassword = 'pass:android'
        if (!(Test-Path -LiteralPath $Keystore -PathType Leaf)) {
            New-Item -ItemType Directory -Force -Path (Split-Path -Parent $Keystore) | Out-Null
            Invoke-BuildTool (Join-Path $JavaHome 'bin\keytool.exe') @('-genkeypair',
                '-keystore', $Keystore, '-storetype', 'PKCS12', '-storepass', 'android',
                '-alias', $KeyAlias, '-keyalg', 'RSA', '-keysize', '2048', '-validity', '10000',
                '-dname', 'CN=MIMIUP Local Debug')
        }
    }
    Invoke-BuildTool $signer @('sign', '--ks', $Keystore, '--ks-key-alias', $KeyAlias,
        '--ks-pass', $signingPassword, '--v1-signing-enabled', 'false', '--v4-signing-enabled', 'false',
        '--out', $signed, $aligned)
    Invoke-BuildTool $signer @('verify', '--min-sdk-version', '27', '--verbose', $signed)
    $output = Join-Path $PSScriptRoot 'build\outputs'
    New-Item -ItemType Directory -Force -Path $output | Out-Null
    $apk = Join-Path $output "MIMIUP-$version.apk"
    Copy-Item -LiteralPath $signed -Destination $apk -Force
    Write-Output $apk
} finally {
    $env:JAVA_HOME = $previousJavaHome
    $resolved = (Resolve-Path -LiteralPath $temporary).ProviderPath
    if ((Split-Path -Parent $resolved) -eq $temporaryRoot -and (Split-Path -Leaf $resolved) -like 'mimiup-build-*') {
        Remove-Item -LiteralPath $resolved -Recurse -Force
    }
}
