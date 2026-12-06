# Terrain World Types

The normal world-preset list now includes:

- **初版地形 / Initial Terrain**: the existing tectonic snapshot generator and its world-seed atlas.
- **龙地形 / Dragon Terrain**: an independent, periodic continental and plate-collision height field.
- **Epic-Terrain**: an upstream data pack available in the Dev data-pack picker for a vanilla Default world.

Epic-Terrain is deliberately not included in either custom preset. Its Minecraft-namespaced
world-generation files replace vanilla noise settings and several vanilla biomes. Enable it
only in a separate Default-world acceptance save.

Run scripts/install-epic-terrain-dev.ps1 to copy the licensed development pack into the
Forge run directory's global data-pack list. When a Dragon Terrain world loads, its height
atlas is exported under that world's dragon-terrain-preview/seed-<seed>/index.html.

Create a new world after changing terrain type. Existing chunks keep their saved terrain.
