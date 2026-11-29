<#
.SYNOPSIS
    ZLibClone 原生 Windows PowerShell 构建脚本（无 Gradle）。
.DESCRIPTION
    按 6 步流水线构建并签名 APK：
    aapt2 compile -> aapt2 link -> javac (-source 8 -target 8) -> d8 (--min-api 21)
    -> .NET ZipArchive (classes.dex 无压缩写入) -> zipalign -f 4 -> apksigner sign & verify
.EXAMPLE
    powershell -ExecutionPolicy Bypass -File tools\build.ps1
.EXAMPLE
    .\tools\build.ps1 -AndroidHome "C:\Android\Sdk" -BuildToolsVersion "33.0.2"
#>
[CmdletBinding()]
param(
    [string]$AndroidHome = $(if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { "C:\Android\Sdk" }),
    [string]$BuildToolsVersion = "33.0.2",
    [string]$PlatformVersion = "android-33",
    [string]$OutDir = "",
    [string]$ApkName = "ZLibClone.apk",
    [string]$Keystore = "",
    [string]$KeystorePass = "zlibclone",
    [string]$KeyAlias = "zlibclone",
    [int]$VersionCode = 10,
    [string]$VersionName = "1.3.0"
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

$Root = Split-Path -Parent $PSScriptRoot
$App = Join-Path $Root "app\src\main"
$Out = if ([string]::IsNullOrWhiteSpace($OutDir)) { Join-Path $Root "build" } else { $OutDir }
$Ks = if ([string]::IsNullOrWhiteSpace($Keystore)) { Join-Path $Root "tools\zlibclone.jks" } else { $Keystore }

$BuildToolsDir = Join-Path $AndroidHome "build-tools\$BuildToolsVersion"
$PlatformJar = Join-Path $AndroidHome "platforms\$PlatformVersion\android.jar"

function Resolve-BuildTool {
    param(
        [AllowNull()][AllowEmptyString()][string]$EnvOverride = "",
        [Parameter(Mandatory = $true)][string[]]$Candidates
    )
    if (-not [string]::IsNullOrWhiteSpace($EnvOverride)) {
        if (Test-Path -LiteralPath $EnvOverride) {
            return $EnvOverride
        }
        throw "Environment override tool not found: $EnvOverride"
    }
    foreach ($candidate in $Candidates) {
        if (Test-Path -LiteralPath $candidate) {
            return $candidate
        }
    }
    throw "Missing build tool. Checked: $($Candidates -join ', ')"
}

function Invoke-Checked {
    param(
        [Parameter(Mandatory = $true)][string]$Exe,
        [Parameter(Mandatory = $true)][string[]]$Arguments
    )
    & $Exe @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "Command failed (exit code $LASTEXITCODE): $Exe"
    }
}

function Write-ArgFile {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][string[]]$Entries
    )
    $formatted = foreach ($item in $Entries) {
        '"' + ($item -replace '\\', '/') + '"'
    }
    $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllLines($Path, $formatted, $utf8NoBom)
}

$Aapt2 = Resolve-BuildTool -EnvOverride ($env:AAPT2_BIN) -Candidates @(
    (Join-Path $BuildToolsDir "aapt2.exe"),
    (Join-Path $BuildToolsDir "aapt2")
)
$D8 = Resolve-BuildTool -EnvOverride ($env:D8_BIN) -Candidates @(
    (Join-Path $BuildToolsDir "d8.bat"),
    (Join-Path $BuildToolsDir "d8")
)
$ZipAlign = Resolve-BuildTool -EnvOverride ($env:ZIPALIGN_BIN) -Candidates @(
    (Join-Path $BuildToolsDir "zipalign.exe"),
    (Join-Path $BuildToolsDir "zipalign")
)
$ApkSigner = Resolve-BuildTool -EnvOverride ($env:APKSIGNER_BIN) -Candidates @(
    (Join-Path $BuildToolsDir "apksigner.bat"),
    (Join-Path $BuildToolsDir "apksigner")
)

if (-not (Test-Path -LiteralPath $PlatformJar)) {
    throw "Missing Android platform jar: $PlatformJar (set -AndroidHome or `$env:ANDROID_HOME)"
}
foreach ($jdkTool in @("javac", "keytool")) {
    if (-not (Get-Command $jdkTool -ErrorAction SilentlyContinue)) {
        throw "Missing JDK tool on PATH: $jdkTool"
    }
}

if (Test-Path -LiteralPath $Out) {
    Remove-Item -LiteralPath $Out -Recurse -Force
}
$ResDir = Join-Path $Out "res"
$GenDir = Join-Path $Out "gen"
$ClassesDir = Join-Path $Out "classes"
$DexDir = Join-Path $Out "dex"
New-Item -ItemType Directory -Path $ResDir, $GenDir, $ClassesDir, $DexDir -Force | Out-Null

$ResZip = Join-Path $Out "res.zip"
$BaseApk = Join-Path $Out "base.apk"
$UnsignedApk = Join-Path $Out "unsigned.apk"
$AlignedApk = Join-Path $Out "aligned.apk"
$FinalApk = Join-Path $Out $ApkName
$SourcesFile = Join-Path $Out "sources.txt"
$ClassesFile = Join-Path $Out "classes.txt"

Write-Host "[1/6] aapt2 compile"
Invoke-Checked -Exe $Aapt2 -Arguments @(
    "compile",
    "--dir", (Join-Path $App "res"),
    "-o", $ResZip
)

Write-Host "[2/6] aapt2 link"
Invoke-Checked -Exe $Aapt2 -Arguments @(
    "link",
    "-o", $BaseApk,
    "-I", $PlatformJar,
    "--manifest", (Join-Path $App "AndroidManifest.xml"),
    "-R", $ResZip,
    "--java", $GenDir,
    "--min-sdk-version", "21",
    "--target-sdk-version", "33",
    "--version-code", "$VersionCode",
    "--version-name", $VersionName,
    "--auto-add-overlay"
)

Write-Host "[3/6] javac"
$JavaFiles = @(
    Get-ChildItem -Path (Join-Path $App "java"), $GenDir -Filter "*.java" -Recurse -File |
    Sort-Object FullName |
    ForEach-Object { $_.FullName }
)
if ($JavaFiles.Count -eq 0) {
    throw "No Java source files found."
}
Write-ArgFile -Path $SourcesFile -Entries $JavaFiles
Invoke-Checked -Exe "javac" -Arguments @(
    "-source", "8",
    "-target", "8",
    "-encoding", "UTF-8",
    "-bootclasspath", $PlatformJar,
    "-classpath", $PlatformJar,
    "-d", $ClassesDir,
    "@$SourcesFile"
)

Write-Host "[4/6] d8 dex"
$ClassFiles = @(
    Get-ChildItem -Path $ClassesDir -Filter "*.class" -Recurse -File |
    Sort-Object FullName |
    ForEach-Object { $_.FullName }
)
if ($ClassFiles.Count -eq 0) {
    throw "No compiled class files found."
}
Write-ArgFile -Path $ClassesFile -Entries $ClassFiles
Invoke-Checked -Exe $D8 -Arguments @(
    "--lib", $PlatformJar,
    "--min-api", "21",
    "--output", $DexDir,
    "@$ClassesFile"
)

Write-Host "[5/6] package (store classes.dex uncompressed + zipalign)"
Copy-Item -LiteralPath $BaseApk -Destination $UnsignedApk -Force
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$DexFiles = @(Get-ChildItem -Path $DexDir -Filter "classes*.dex" -File | Sort-Object Name)
if ($DexFiles.Count -eq 0) {
    throw "d8 did not emit classes.dex under $DexDir"
}
$Archive = [System.IO.Compression.ZipFile]::Open($UnsignedApk, [System.IO.Compression.ZipArchiveMode]::Update)
try {
    foreach ($dex in $DexFiles) {
        $existing = $Archive.GetEntry($dex.Name)
        if ($null -ne $existing) {
            $existing.Delete()
        }
        [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
            $Archive,
            $dex.FullName,
            $dex.Name,
            [System.IO.Compression.CompressionLevel]::NoCompression
        ) | Out-Null
    }
} finally {
    $Archive.Dispose()
}
Invoke-Checked -Exe $ZipAlign -Arguments @(
    "-f", "4",
    $UnsignedApk,
    $AlignedApk
)

Write-Host "[6/6] sign & verify"
if (-not (Test-Path -LiteralPath $Ks)) {
    $ksParent = Split-Path -Parent $Ks
    if (-not (Test-Path -LiteralPath $ksParent)) {
        New-Item -ItemType Directory -Path $ksParent -Force | Out-Null
    }
    Invoke-Checked -Exe "keytool" -Arguments @(
        "-genkeypair", "-v",
        "-keystore", $Ks,
        "-alias", $KeyAlias,
        "-keyalg", "RSA",
        "-keysize", "2048",
        "-validity", "10950",
        "-storepass", $KeystorePass,
        "-keypass", $KeystorePass,
        "-dname", "CN=ZLibClone, OU=Clone, O=ZLibClone, L=CN, C=CN"
    )
}
Invoke-Checked -Exe $ApkSigner -Arguments @(
    "sign",
    "--ks", $Ks,
    "--ks-pass", "pass:$KeystorePass",
    "--key-pass", "pass:$KeystorePass",
    "--out", $FinalApk,
    $AlignedApk
)
Invoke-Checked -Exe $ApkSigner -Arguments @(
    "verify",
    "--verbose",
    $FinalApk
)

$Size = (Get-Item -LiteralPath $FinalApk).Length
Write-Host "OK -> $FinalApk ($Size bytes)"
