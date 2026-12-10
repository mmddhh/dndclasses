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
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

# Minecraft looks up ZIP entries by their exact slash-separated resource paths.
$tempArchive = "$archive.$([Guid]::NewGuid()).tmp"
try {
    $zip = [IO.Compression.ZipFile]::Open($tempArchive, [IO.Compression.ZipArchiveMode]::Create)
    try {
        foreach ($file in Get-ChildItem -LiteralPath $source -Recurse -File) {
            $entry = $file.FullName.Substring($source.Length + 1).Replace([char]92, [char]47)
            [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile(
                $zip, $file.FullName, $entry, [IO.Compression.CompressionLevel]::Optimal)
        }
    } finally {
        $zip.Dispose()
    }
    $zip = [IO.Compression.ZipFile]::OpenRead($tempArchive)
    try {
        foreach ($entry in @('pack.mcmeta', 'data/minecraft/worldgen/noise_settings/overworld.json',
                'data/minecraft/dimension_type/overworld.json',
                'data/epic_terrain/worldgen/world_preset/epic_terrain.json')) {
            if ($null -eq $zip.GetEntry($entry)) { throw "Missing ZIP resource: $entry" }
        }
    } finally {
        $zip.Dispose()
    }
    if ([IO.File]::Exists($archive)) {
        [IO.File]::Replace($tempArchive, $archive, [NullString]::Value)
    } else {
        [IO.File]::Move($tempArchive, $archive)
    }
} finally {
    [IO.File]::Delete($tempArchive)
}
Write-Host "Epic-Terrain source folder: $target"
Write-Host "Drag this pack into the Minecraft Create World > Data Packs screen: $archive"
