param([string]$Serial, [string]$Model = 'base')
$ErrorActionPreference = 'Stop'
$adb = Join-Path $PSScriptRoot '.deps/platform-tools/adb.exe'
if (-not (Test-Path $adb)) { $adb = 'adb' }
$device = @()
if ($Serial) { $device = @('-s', $Serial) }
& $adb @device reverse tcp:8876 tcp:8876
if ($LASTEXITCODE -ne 0) {
    throw 'Connect an Android phone, enable USB debugging, and accept the debugging prompt on the phone.'
}
try {
    python (Join-Path $PSScriptRoot 'local_engine.py') --model $Model
    if ($LASTEXITCODE -ne 0) { throw 'The Windows processing engine stopped with an error.' }
} finally {
    & $adb @device reverse --remove tcp:8876
}
