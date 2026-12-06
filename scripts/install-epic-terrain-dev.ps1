$ErrorActionPreference = 'Stop'

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$source = Join-Path $repoRoot 'dev-resources/datapacks/epic-terrain'
$dataPackFolder = Join-Path $repoRoot 'run/datapacks'
$target = Join-Path $dataPackFolder 'Epic-Terrain-1.20.1'
$archive = Join-Path $dataPackFolder 'Epic-Terrain-1.20.1.zip'

if (-not (Test-Path (Join-Path $source 'pack.mcmeta'))) {
    throw "Epic-Terrain dev data pack is missing: $source"
}

New-Item -ItemType Directory -Force -Path $target | Out-Null
Copy-Item -Path (Join-Path $source '*') -Destination $target -Recurse -Force
if (Test-Path $archive) {
    Remove-Item -LiteralPath $archive -Force
}
Compress-Archive -Path (Join-Path $source '*') -DestinationPath $archive -CompressionLevel Optimal
Write-Host "Epic-Terrain source folder: $target"
Write-Host "Drag this pack into the Minecraft Create World > Data Packs screen: $archive"
