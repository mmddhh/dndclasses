# Terrain World Types

The normal world-preset list now includes:

- **初版地形 / Initial Terrain**: the existing tectonic snapshot generator and its world-seed atlas.
- **龙地形 / Dragon Terrain**: an independent, periodic continental and plate-collision height field.
- **Epic-Terrain**: an upstream data pack whose preset appears in the normal world-type list when the pack is enabled.

Epic-Terrain is deliberately not included in either custom preset. Its Minecraft-namespaced
world-generation files replace vanilla noise settings and several vanilla biomes. Enable it
only in a separate Default-world acceptance save. The Dev copy adds a small independent
world-preset definition and normal tag entry, so the world-type screen offers
**Epic-Terrain (Default World)**. The selected preset still uses minecraft:overworld;
Epic-Terrain supplies the active noise settings and biome data.

Run scripts/install-epic-terrain-dev.ps1 to stage the licensed development pack and create
run/datapacks/Epic-Terrain-1.20.1.zip. On the Create World screen, open **Data Packs** and
drag that zip into the Minecraft window. Enable it and reload the list; then choose
**Epic-Terrain (Default World)**.
When a Dragon Terrain world loads, its height atlas is exported under that world's
dragon-terrain-preview/seed-<seed>/index.html.

Create a new world after changing terrain type. Existing chunks keep their saved terrain.
