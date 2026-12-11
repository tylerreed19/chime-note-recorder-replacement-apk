param(
    [string]$Jdk = $env:JAVA_HOME,
    [string]$Platform,
    [string]$BuildTools,
    [string]$Dependencies = (Join-Path $PSScriptRoot '.deps'),
    [string]$Scratch = (Join-Path $PSScriptRoot 'build'),
    [string]$OutDir = (Join-Path $PSScriptRoot 'dist'),
    [string]$Keystore,
    [string]$KeyAlias = 'notesync-release'
)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$sdk = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { $env:ANDROID_HOME }
if (-not $sdk) { $sdk = Join-Path $env:LOCALAPPDATA 'Android/Sdk' }
if (-not $Platform) { $Platform = Join-Path $sdk 'platforms/android-35' }
if (-not $BuildTools) { $BuildTools = Join-Path $sdk 'build-tools/36.0.0' }

function Invoke-Checked([string]$Program, [string[]]$Arguments) {
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Program exited with code $LASTEXITCODE." }
}

if (-not $Jdk -or -not (Test-Path -LiteralPath (Join-Path $Jdk 'bin/javac.exe'))) {
    throw 'Install JDK 21 and set JAVA_HOME, or pass -Jdk.'
}
$env:JAVA_HOME = (Resolve-Path -LiteralPath $Jdk).Path
$android = Join-Path $Platform 'android.jar'
if (-not (Test-Path -LiteralPath $android) -or -not (Test-Path -LiteralPath (Join-Path $BuildTools 'aapt2.exe'))) {
    throw 'Install Android SDK Platform 35 and Build Tools 36.0.0, or pass their paths.'
}
$speechJar = Join-Path $Dependencies 'sherpa-classes.jar'
$kotlinJar = Join-Path $Dependencies 'kotlin-stdlib.jar'
foreach ($dependency in @($speechJar, $kotlinJar)) {
    if (-not (Test-Path -LiteralPath $dependency)) { throw 'Run prepare-dependencies.ps1 before building.' }
}

$classes = Join-Path $Scratch 'classes'
$dex = Join-Path $Scratch 'dex'
New-Item -ItemType Directory -Force $classes, $dex, $OutDir | Out-Null
$source = @(Get-ChildItem (Join-Path $root 'app/src') -Recurse -Filter '*.java' | ForEach-Object FullName)
Invoke-Checked (Join-Path $Jdk 'bin/javac.exe') (@('-encoding','UTF-8','--release','8','-classpath',"$android;$speechJar;$kotlinJar",'-d',$classes) + $source)
$bytecode = @(Get-ChildItem $classes -Recurse -Filter '*.class' | ForEach-Object FullName)
Invoke-Checked (Join-Path $BuildTools 'd8.bat') (@('--lib',$android,'--min-api','26','--output',$dex,$speechJar,$kotlinJar) + $bytecode)

$resources = Join-Path $Scratch 'resources.zip'
$base = Join-Path $Scratch 'base.apk'
$unsigned = Join-Path $Scratch 'unsigned.apk'
$aligned = Join-Path $Scratch 'aligned.apk'
Invoke-Checked (Join-Path $BuildTools 'aapt2.exe') @('compile','--dir',(Join-Path $root 'app/res'),'-o',$resources)
Invoke-Checked (Join-Path $BuildTools 'aapt2.exe') @('link','-I',$android,'--manifest',(Join-Path $root 'app/AndroidManifest.xml'),'-o',$base,$resources)
Invoke-Checked 'python' @((Join-Path $root 'pack.py'),$base,$dex,$Dependencies,$root,$unsigned)
Invoke-Checked (Join-Path $BuildTools 'zipalign.exe') @('-f','-P','16','4',$unsigned,$aligned)
if ($Keystore) {
    $output = Join-Path $OutDir 'NoteSync-Community.apk'
    $signer = Join-Path $BuildTools 'apksigner.bat'
    $signing = @('sign','--ks',$Keystore,'--ks-key-alias',$KeyAlias,'--v4-signing-enabled','false','--out',$output)
    if ($env:NOTESYNC_KEYSTORE_PASSWORD) { $signing += @('--ks-pass','env:NOTESYNC_KEYSTORE_PASSWORD') }
    Invoke-Checked $signer ($signing + @($aligned))
    Invoke-Checked $signer @('verify','--verbose',$output)
} else {
    $output = Join-Path $OutDir 'NoteSync-Community-unsigned.apk'
    Copy-Item -LiteralPath $aligned -Destination $output -Force
}
Invoke-Checked (Join-Path $BuildTools 'zipalign.exe') @('-c','-P','16','4',$output)
Get-Item -LiteralPath $output | Select-Object FullName,Length
