param([string]$Dependencies = (Join-Path $PSScriptRoot '.deps'))
$ErrorActionPreference = 'Stop'
New-Item -Type Directory -Force $Dependencies | Out-Null
$manifest = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'dependencies.json') -Raw | ConvertFrom-Json
foreach ($item in $manifest) {
    $target = Join-Path $Dependencies $item.file
    if ((Test-Path -LiteralPath $target) -and (Get-FileHash -LiteralPath $target).Hash -eq $item.sha256) { continue }
    $temporary = $target + '.part'
    Write-Host "Fetching $($item.file)"
    & curl.exe -fL --retry 2 --output $temporary $item.url
    if ($LASTEXITCODE -ne 0) { throw "Download failed for $($item.file)." }
    if ((Get-FileHash -LiteralPath $temporary).Hash -ne $item.sha256) { throw "Checksum mismatch for $($item.file)." }
    Move-Item -LiteralPath $temporary -Destination $target -Force
}
foreach ($archive in @('sherpa-onnx-whisper-base.tar.bz2','pyannote-segmentation.tar.bz2','llama-b13171-bin-android-arm64.tar.gz')) {
    $target = $Dependencies
    if ($archive -match '^llama') {
        $target = Join-Path $Dependencies 'llama-b13171-bin-android-arm64'
        New-Item -ItemType Directory -Force $target | Out-Null
    } elseif ($archive -match '^sherpa-onnx-whisper') {
        $target = Join-Path $Dependencies 'whisper'
        New-Item -ItemType Directory -Force $target | Out-Null
    }
    & tar.exe -xf (Join-Path $Dependencies $archive) -C $target
    if ($LASTEXITCODE -ne 0) { throw "Could not extract $archive." }
}
& python -c 'import shutil, sys, zipfile; from pathlib import Path; work=Path(sys.argv[1]); z=zipfile.ZipFile(work / "sherpa-onnx-2.0.4.aar"); source=z.open("classes.jar"); target=(work / "sherpa-classes.jar").open("wb"); shutil.copyfileobj(source,target); target.close(); source.close(); z.close()' $Dependencies
if ($LASTEXITCODE -ne 0) { throw 'Could not extract the sherpa-onnx Java classes.' }
