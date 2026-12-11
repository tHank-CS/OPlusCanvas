#Requires -Version 7.0
[CmdletBinding()]
param(
    [string]$Sdk = $env:ANDROID_HOME,
    [string]$Jdk = $env:JAVA_HOME,
    [string]$BuildToolsVersion = '37.0.0',
    [string]$BuildTools,
    [string]$AndroidJar,
    [string]$KeyStore,
    [string]$KeyAlias = 'opluscanvas'
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
if (!$Sdk) { $Sdk = $env:ANDROID_SDK_ROOT }
if (!$Sdk -and $env:LOCALAPPDATA) { $Sdk = Join-Path $env:LOCALAPPDATA 'Android/Sdk' }
if (!$AndroidJar) {
    if (!$Sdk) { throw 'Set ANDROID_HOME or supply -Sdk.' }
    $AndroidJar = Join-Path $Sdk 'platforms/android-36/android.jar'
}
if (!$BuildTools) {
    if (!$Sdk) { throw 'Set ANDROID_HOME or supply -Sdk.' }
    $BuildTools = Join-Path $Sdk "build-tools/$BuildToolsVersion"
}
if (!$Jdk) {
    $versionInfo = & java.exe -XshowSettings:properties -version 2>&1
    $jdkLine = $versionInfo | Select-String '^\s*java\.home\s*=\s*(.+)$' | Select-Object -First 1
    if (!$jdkLine) { throw 'Set JAVA_HOME to a JDK version 17 or newer.' }
    $Jdk = $jdkLine.Matches[0].Groups[1].Value.Trim()
}
$AndroidJar = (Resolve-Path -LiteralPath $AndroidJar).Path
$BuildTools = (Resolve-Path -LiteralPath $BuildTools).Path
$main = Join-Path $PSScriptRoot 'src/main'
$manifestFile = Join-Path $main 'AndroidManifest.xml'
[xml]$manifest = Get-Content -LiteralPath $manifestFile -Raw
$package = $manifest.DocumentElement.GetAttribute('package')
$version = $manifest.DocumentElement.GetAttribute('versionName', 'http://schemas.android.com/apk/res/android')
$runDirectory = Join-Path $PSScriptRoot ('build/' + (Get-Date -Format 'yyyyMMdd-HHmmss') + '-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
$generated = Join-Path $runDirectory 'generated'
$classes = Join-Path $runDirectory 'classes'
$testClasses = Join-Path $runDirectory 'test-classes'
$dex = Join-Path $runDirectory 'dex'
$signing = Join-Path $PSScriptRoot '.local-signing'
$java = Join-Path $Jdk 'bin/java.exe'
$javac = Join-Path $Jdk 'bin/javac.exe'
$keytool = Join-Path $Jdk 'bin/keytool.exe'
$jar = Join-Path $Jdk 'bin/jar.exe'
$aapt = Join-Path $BuildTools 'aapt2.exe'
$zipalign = Join-Path $BuildTools 'zipalign.exe'
$signer = Join-Path $BuildTools 'lib/apksigner.jar'
$d8 = Join-Path $BuildTools 'lib/d8.jar'
foreach ($tool in $java, $javac, $keytool, $jar, $aapt, $zipalign, $signer, $d8) {
    if (!(Test-Path -LiteralPath $tool -PathType Leaf)) { throw "Build tool missing: $tool" }
}

function Invoke-Checked([string]$Tool, [string[]]$Arguments) {
    & $Tool @Arguments
    if ($LASTEXITCODE -ne 0) { throw "Failed with exit code $LASTEXITCODE ($Tool)" }
}

function Invoke-ProjectTool([string]$Tool, [string[]]$Arguments) {
    Push-Location -LiteralPath $PSScriptRoot
    try { Invoke-Checked $Tool $Arguments }
    finally { Pop-Location }
}

New-Item -ItemType Directory -Path @($generated, $classes, $testClasses, $dex) -Force | Out-Null
$xposedJar = Join-Path $runDirectory 'xposed-api-82.jar'
$apiUri = 'https://api.xposed.info/de/robv/android/xposed/api/82/api-82.jar'
$apiHash = 'F48C635F1C7469FDEC0E00AD2EA0B7A6B2F5B55065784A35B7CA3A84615E8E25'
Invoke-WebRequest -Uri $apiUri -OutFile $xposedJar -TimeoutSec 30
if ((Get-FileHash -LiteralPath $xposedJar -Algorithm SHA256).Hash -cne $apiHash) {
    throw 'The Xposed API 82 JAR does not match its pinned SHA-256.'
}
$unpackedApk = Join-Path $runDirectory 'resources.apk'
$alignedApk = Join-Path $runDirectory 'aligned.apk'
$finalApk = Join-Path $runDirectory "OPlusCanvas-$version.apk"
$classJar = Join-Path $runDirectory 'module-classes.jar'
$nativeOutput = [IO.Path]::GetRelativePath($PSScriptRoot, $runDirectory)
$nativeAndroidJar = $AndroidJar
if ($AndroidJar -match '[^\x00-\x7f]') {
    Copy-Item -LiteralPath $AndroidJar -Destination (Join-Path $runDirectory 'android.jar')
    $nativeAndroidJar = Join-Path $nativeOutput 'android.jar'
}

# Relative project paths let native SDK tools run from non-ASCII checkout directories.
Invoke-ProjectTool $aapt @('compile', '--dir', 'src/main/res', '-o', (Join-Path $nativeOutput 'resources.zip'))
Invoke-ProjectTool $aapt @('link', '-I', $nativeAndroidJar, '--manifest', 'src/main/AndroidManifest.xml',
    '--java', (Join-Path $nativeOutput 'generated'), '-A', 'src/main/assets',
    '-o', (Join-Path $nativeOutput 'resources.apk'), (Join-Path $nativeOutput 'resources.zip'))
$sources = (Get-ChildItem -LiteralPath @((Join-Path $main 'java'), $generated) -Recurse -Filter '*.java' -File).FullName
Invoke-Checked $javac (@('-encoding', 'UTF-8', '--release', '17', '-classpath', "$AndroidJar;$xposedJar", '-d', $classes) + $sources)
$testSources = (Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot 'src/test/java') -Recurse -Filter '*.java' -File).FullName
Invoke-Checked $javac (@('-encoding', 'UTF-8', '--release', '17', '-classpath', $classes, '-d', $testClasses) + $testSources)
Invoke-Checked $java @('-cp', "$testClasses;$classes", "$package.DeviceKeysTest")
Invoke-Checked $java @('-cp', "$testClasses;$classes", "$package.HostArtworkStoreTest", (Join-Path $runDirectory 'host-cache-test'))
Invoke-Checked $jar @('--create', '--file', $classJar, '-C', $classes, '.')
Invoke-Checked $java @('-cp', $d8, 'com.android.tools.r8.D8', '--release', '--min-api', '30', '--lib', $AndroidJar,
    '--classpath', $xposedJar, '--output', $dex, $classJar)

Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::Open($unpackedApk, [IO.Compression.ZipArchiveMode]::Update)
try {
    foreach ($dexFile in Get-ChildItem -LiteralPath $dex -Filter 'classes*.dex' -File) {
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $dexFile.FullName, $dexFile.Name) | Out-Null
    }
} finally {
    $zip.Dispose()
}
Invoke-ProjectTool $zipalign @('-f', '4', (Join-Path $nativeOutput 'resources.apk'), (Join-Path $nativeOutput 'aligned.apk'))

if ($KeyStore) {
    $KeyStore = (Resolve-Path -LiteralPath $KeyStore).Path
    if ([string]::IsNullOrEmpty($env:OPLUSCANVAS_SIGNING_PASSWORD)) {
        throw 'Set OPLUSCANVAS_SIGNING_PASSWORD in the current environment to use the supplied signing key.'
    }
    Invoke-Checked $java @('-jar', $signer, 'sign', '--ks', $KeyStore, '--ks-key-alias', $KeyAlias,
        '--ks-pass', 'env:OPLUSCANVAS_SIGNING_PASSWORD', '--v4-signing-enabled', 'false', '--out', $finalApk, $alignedApk)
} else {
    New-Item -ItemType Directory -Path $signing -Force | Out-Null
    $localKey = Join-Path $signing 'test-key.p12'
    $protectedPassword = Join-Path $signing 'test-key.dpapi'
    $hasKey = Test-Path -LiteralPath $localKey -PathType Leaf
    if ($hasKey -ne (Test-Path -LiteralPath $protectedPassword -PathType Leaf)) {
        throw 'The local test signing files are incomplete. Restore the matched pair.'
    }
    if ($hasKey) {
        $password = Get-Content -LiteralPath $protectedPassword -Raw | ConvertTo-SecureString
    } else {
        $random = [Security.Cryptography.RandomNumberGenerator]::GetBytes(32)
        $password = ConvertTo-SecureString -String ([Convert]::ToHexString($random)) -AsPlainText -Force
    }
    $env:OPLUSCANVAS_DEV_SIGNING_PASSWORD = [System.Net.NetworkCredential]::new('', $password).Password
    try {
        if (!$hasKey) {
            $pendingKey = Join-Path $runDirectory 'test-signing.p12'
            Invoke-Checked $keytool @('-genkeypair', '-storetype', 'PKCS12', '-keystore', $pendingKey,
                '-storepass:env', 'OPLUSCANVAS_DEV_SIGNING_PASSWORD', '-alias', 'opluscanvas-test', '-keyalg', 'RSA',
                '-keysize', '2048', '-validity', '3650', '-dname', 'CN=OPlusCanvas Local Test')
            $password | ConvertFrom-SecureString | Set-Content -LiteralPath $protectedPassword -Encoding ascii -NoNewline
            Move-Item -LiteralPath $pendingKey -Destination $localKey
        }
        Invoke-Checked $java @('-jar', $signer, 'sign', '--ks', $localKey, '--ks-key-alias', 'opluscanvas-test',
            '--ks-pass', 'env:OPLUSCANVAS_DEV_SIGNING_PASSWORD', '--v4-signing-enabled', 'false', '--out', $finalApk, $alignedApk)
    } finally {
        Remove-Item Env:OPLUSCANVAS_DEV_SIGNING_PASSWORD -ErrorAction SilentlyContinue
    }
}
Invoke-ProjectTool $zipalign @('-c', '4', (Join-Path $nativeOutput "OPlusCanvas-$version.apk"))
Invoke-Checked $java @('-jar', $signer, 'verify', '--verbose', $finalApk)
$apk = [IO.Compression.ZipFile]::OpenRead($finalApk)
try {
    $entry = $apk.GetEntry('assets/xposed_init')
    if (!$entry -or !$apk.GetEntry('classes.dex')) { throw 'Missing Xposed entry point or DEX' }
    $reader = [IO.StreamReader]::new($entry.Open())
    try { if ($reader.ReadToEnd().Trim() -cne "$package.SpaceHook") { throw 'Unexpected Xposed entry point' } }
    finally { $reader.Dispose() }
} finally { $apk.Dispose() }
Get-FileHash -LiteralPath $finalApk -Algorithm SHA256 | Format-List Algorithm, Hash, Path
