$ErrorActionPreference = 'Stop'

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$source = Join-Path $repoRoot 'dev-resources/datapacks/epic-terrain'
$target = Join-Path $repoRoot 'run/datapacks/Epic-Terrain-1.20.1'

if (-not (Test-Path (Join-Path $source 'pack.mcmeta'))) {
    throw "Epic-Terrain dev data pack is missing: $source"
}

New-Item -ItemType Directory -Force -Path $target | Out-Null
Copy-Item -Path (Join-Path $source '*') -Destination $target -Recurse -Force
Write-Host "Installed Epic-Terrain in the Dev data-pack folder: $target"
