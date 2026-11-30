package mdh.dndclasses.worldgen.mc;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import mdh.dndclasses.worldgen.terrain.TerrainColumns;
import mdh.dndclasses.worldgen.terrain.TerrainBiomeSource;
import mdh.dndclasses.worldgen.terrain.WorldTopology;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.Carvers;
import net.minecraft.tags.StructureTags;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.carver.CanyonCarverConfiguration;
import net.minecraft.world.level.levelgen.carver.CarvingContext;
import net.minecraft.world.level.levelgen.carver.WorldCarver;
import net.minecraft.world.level.levelgen.heightproviders.ConstantHeight;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.Optional;

/**
 * First in-game terrain adapter. It deliberately uses a finite vanilla world (no SpatialLoop yet)
 * so the terrain model can be inspected with a map mod before the loop provider is fixed.
 */
public final class TerrainChunkGenerator extends ChunkGenerator {

    public static final Codec<TerrainChunkGenerator> CODEC = RecordCodecBuilder.create(instance ->
            instance.group(
                    BiomeSource.CODEC.fieldOf("biome_source").forGetter(generator -> generator.biomeSource),
                    Codec.LONG.optionalFieldOf("seed", 12345L).forGetter(generator -> generator.columns.seed())
            ).apply(instance, TerrainChunkGenerator::new));

    private static final int MIN_Y = TerrainColumns.MIN_Y;
    private static final int HEIGHT = TerrainColumns.HEIGHT;
    private static final int SEA_LEVEL = TerrainColumns.SEA_LEVEL;
    private static final BlockState STONE = Blocks.STONE.defaultBlockState();
    private static final BlockState DEEPSLATE = Blocks.DEEPSLATE.defaultBlockState();
    private static final BlockState BEDROCK = Blocks.BEDROCK.defaultBlockState();
    private static final BlockState WATER = Blocks.WATER.defaultBlockState();
    private static final BlockState GRASS = Blocks.GRASS_BLOCK.defaultBlockState();
    private static final BlockState DIRT = Blocks.DIRT.defaultBlockState();
    private static final BlockState CAVE_AIR = Blocks.CAVE_AIR.defaultBlockState();
    private static final BlockState SAND = Blocks.SAND.defaultBlockState();
    private static final BlockState GRAVEL = Blocks.GRAVEL.defaultBlockState();
    private static final BlockState SNOW = Blocks.SNOW_BLOCK.defaultBlockState();
    private static final BlockState ICE = Blocks.ICE.defaultBlockState();
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final BlockState FOUNDATION = Blocks.COBBLESTONE.defaultBlockState();
    private static final Aquifer.FluidStatus DRY_CANYON = new Aquifer.FluidStatus(MIN_Y, AIR);
    private static final Aquifer CANYON_AQUIFER = Aquifer.createDisabled((x, y, z) -> DRY_CANYON);

    private volatile TerrainColumns columns;

    public TerrainChunkGenerator(BiomeSource biomeSource, long seed) {
        super(biomeSource, decoration(biomeSource));
        setWorldSeed(seed);
    }

    private static Function<Holder<Biome>, BiomeGenerationSettings> decoration(BiomeSource source) {
        if (!(source instanceof TerrainBiomeSource terrain) || !terrain.usesSnapshot()) {
            return biome -> biome.value().getGenerationSettings();
        }
        var cache = new ConcurrentHashMap<Holder<Biome>, BiomeGenerationSettings>();
        return biome -> cache.computeIfAbsent(biome, key -> {
            var original = key.value().getGenerationSettings();
            var builder = new BiomeGenerationSettings.PlainBuilder();
            for (var carving : GenerationStep.Carving.values()) {
                for (var carver : original.getCarvers(carving)) builder.addCarver(carving, carver);
            }
            var stages = original.features();
            for (int step = 0; step < stages.size(); step++) {
                for (var placed : stages.get(step)) {
                    // The block sampler already applies regional and alpine snow and ice.
                    if (placed.value().feature().value().feature() != Feature.FREEZE_TOP_LAYER) {
                        builder.addFeature(step, placed);
                    }
                }
            }
            return builder.build();
        });
    }

    public void setWorldSeed(long worldSeed) {
        if (biomeSource instanceof TerrainBiomeSource terrainBiomes) {
            columns = terrainBiomes.columnsForSeed(worldSeed);
        } else if (columns == null || columns.seed() != worldSeed) {
            columns = new TerrainColumns(worldSeed);
        }
    }

    public boolean usesSnapshot() {
        return biomeSource instanceof TerrainBiomeSource terrainBiomes && terrainBiomes.usesSnapshot();
    }

    public void bindWorld(long seed, java.nio.file.Path saveRoot) {
        if (biomeSource instanceof TerrainBiomeSource terrainBiomes) {
            columns = terrainBiomes.bindWorld(seed, saveRoot);
        } else {
            setWorldSeed(seed);
        }
    }

    @Override
    protected Codec<? extends ChunkGenerator> codec() {
        return CODEC;
    }

    @Override
    public void applyCarvers(WorldGenRegion region, long seed, RandomState randomState,
                             BiomeManager biomeManager, StructureManager structureManager,
                             ChunkAccess chunk, net.minecraft.world.level.levelgen.GenerationStep.Carving step) {
        if (!usesSnapshot() || step != GenerationStep.Carving.AIR || !(chunk instanceof ProtoChunk proto)) return;
        var registry = region.registryAccess();
        var configured = registry.registryOrThrow(Registries.CONFIGURED_CARVER).getHolderOrThrow(Carvers.CANYON).value();
        if (!(configured.config() instanceof CanyonCarverConfiguration vanilla)) return;
        var random = new WorldgenRandom(new LegacyRandomSource(0));
        var origin = chunk.getPos();
        var mask = proto.getOrCreateCarvingMask(step);
        var sampler = columns;
        CarvingContext context = null;
        for (int dz = -8; dz <= 8; dz++) {
            for (int dx = -8; dx <= 8; dx++) {
                var start = new net.minecraft.world.level.ChunkPos(origin.x + dx, origin.z + dz);
                random.setLargeFeatureSeed(seed ^ 0x551C6D3FL, start.x, start.z);
                if (!WorldCarver.CANYON.isStartChunk(vanilla, random)) continue;
                var column = sampler.sample(start.getMiddleBlockX(), start.getMiddleBlockZ());
                if (column.water() > column.ground() || column.bank()) continue;
                if (context == null) {
                    var settings = registry.registryOrThrow(Registries.NOISE_SETTINGS)
                            .getHolderOrThrow(NoiseGeneratorSettings.OVERWORLD);
                    var adapter = new NoiseBasedChunkGenerator(biomeSource, settings) {
                        @Override public int getGenDepth() { return HEIGHT; }
                        @Override public int getMinY() { return MIN_Y; }
                    };
                    context = new CarvingContext(adapter, registry, chunk.getHeightAccessorForGeneration(),
                            null, randomState, settings.value().surfaceRule()) {
                        @Override
                        public Optional<BlockState> topMaterial(Function<BlockPos, Holder<Biome>> biomes,
                                                                 ChunkAccess target, BlockPos pos, boolean fluid) {
                            return Optional.of(GRASS);
                        }
                    };
                    var protectedColumns = new boolean[256];
                    for (int z = 0; z < 16; z++) {
                        for (int x = 0; x < 16; x++) {
                            int wx = origin.getBlockX(x), wz = origin.getBlockZ(z);
                            protectedColumns[(z << 4) | x] = protectsWater(sampler, wx, wz);
                        }
                    }
                    mask.setAdditionalMask((x, y, z) -> protectedColumns[((z & 15) << 4) | (x & 15)]);
                }
                var canyon = new CanyonCarverConfiguration(vanilla.probability,
                        ConstantHeight.of(VerticalAnchor.absolute(column.ground() - 5)),
                        vanilla.yScale, vanilla.lavaLevel, vanilla.debugSettings, vanilla.replaceable,
                        vanilla.verticalRotation, vanilla.shape);
                WorldCarver.CANYON.carve(context, canyon, chunk, biomeManager::getBiome, random,
                        CANYON_AQUIFER, start, mask);
            }
        }
    }

    private static boolean protectsWater(TerrainColumns sampler, int x, int z) {
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                var column = sampler.sample(x + dx, z + dz);
                if (column.water() > column.ground() || column.bank()) return true;
            }
        }
        return false;
    }

    @Override
    public void buildSurface(WorldGenRegion region, StructureManager structureManager,
                             RandomState randomState, ChunkAccess chunk) {
    }

    @Override
    public void spawnOriginalMobs(WorldGenRegion region) {
    }

    @Override
    public void applyBiomeDecoration(net.minecraft.world.level.WorldGenLevel level,
                                     ChunkAccess chunk, StructureManager structureManager) {
        super.applyBiomeDecoration(level, chunk, structureManager);
        if (!usesSnapshot() || !structureManager.shouldGenerateStructures()) return;
        var registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        var origin = chunk.getPos();
        var villages = structureManager.startsForStructure(origin, structure -> registry.getResourceKey(structure)
                .flatMap(registry::getHolder).filter(holder -> holder.is(StructureTags.VILLAGE)).isPresent());
        var pos = new BlockPos.MutableBlockPos();
        for (var village : villages) {
            for (var piece : village.getPieces()) {
                if (!(piece instanceof PoolElementStructurePiece house)
                        || house.getElement().getProjection() != StructureTemplatePool.Projection.RIGID) continue;
                var box = piece.getBoundingBox();
                for (int z = Math.max(box.minZ(), origin.getMinBlockZ()); z <= Math.min(box.maxZ(), origin.getMaxBlockZ()); z++) {
                    for (int x = Math.max(box.minX(), origin.getMinBlockX()); x <= Math.min(box.maxX(), origin.getMaxBlockX()); x++) {
                        int floor = box.minY() + house.getGroundLevelDelta() - 1;
                        if (floor <= level.getMinBuildHeight()
                                || !level.getBlockState(pos.set(x, floor, z)).isSolidRender(level, pos)) continue;
                        int y = floor - 1;
                        while (y >= level.getMinBuildHeight() && level.isEmptyBlock(pos.set(x, y, z))) y--;
                        if (y < level.getMinBuildHeight() || !level.getBlockState(pos).blocksMotion()) continue;
                        for (int fillY = y + 1; fillY < floor; fillY++) {
                            level.setBlock(pos.set(x, fillY, z), FOUNDATION, 2);
                        }
                    }
                }
            }
        }
    }

    @Override
    public int getGenDepth() {
        return HEIGHT;
    }

    @Override
    public int getSeaLevel() {
        return SEA_LEVEL;
    }

    @Override
    public int getMinY() {
        return MIN_Y;
    }

    @Override
    public CompletableFuture<ChunkAccess> fillFromNoise(Executor executor, Blender blender,
                                                       RandomState randomState,
                                                       StructureManager structureManager,
                                                       ChunkAccess chunk) {
        return CompletableFuture.supplyAsync(() -> {
            fill(chunk);
            return chunk;
        }, executor);
    }

    private void fill(ChunkAccess chunk) {
        if (chunk instanceof ProtoChunk proto && !proto.getStatus().isOrAfter(ChunkStatus.NOISE)) {
            LevelChunkSection[] sections = chunk.getSections();
            for (var section : sections) section.acquire();
            try {
                fill(chunk, sections);
            } finally {
                for (var section : sections) section.release();
            }
        } else fill(chunk, null);
    }

    private void fill(ChunkAccess chunk, LevelChunkSection[] sections) {
        TerrainColumns sampler = columns;
        int minX = chunk.getPos().getMinBlockX();
        int minZ = chunk.getPos().getMinBlockZ();
        int bottom = Math.max(MIN_Y, chunk.getMinBuildHeight());
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        Heightmap floor = sections == null ? null : chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG);
        Heightmap surfaceMap = sections == null ? null : chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG);
        for (int z = minZ; z < minZ + 16; z++) {
            for (int x = minX; x < minX + 16; x++) {
                TerrainColumns.Column column = sampler.sample(x, z);
                BlockState surface = groundState(column, x, z);
                int sediment = sedimentFloor(sampler, column, x, z);
                int top = Math.min(top(column), chunk.getMaxBuildHeight() - 1);
                int floorY = bottom - 1;
                BlockState floorState = BEDROCK, topState = AIR;
                for (int y = bottom; y <= top; y++) {
                    BlockState state = blockAt(sampler, column, surface, sediment, x, y, z);
                    if (sections == null) {
                        chunk.setBlockState(pos.set(x, y, z), state, false);
                    } else {
                        sections[chunk.getSectionIndex(y)].setBlockState(x & 15, y & 15, z & 15, state, false);
                        if (state.blocksMotion()) { floorY = y; floorState = state; }
                        if (y == top) topState = state;
                    }
                }
                if (sections != null && top >= bottom) {
                    if (floorY >= bottom) floor.update(x & 15, floorY, z & 15, floorState);
                    surfaceMap.update(x & 15, top, z & 15, topState);
                }
            }
        }
    }

    private static int top(TerrainColumns.Column column) {
        return Math.max(column.ground(), column.water());
    }

    private static BlockState blockAt(TerrainColumns sampler, TerrainColumns.Column column,
                                      BlockState surface, int sediment, int x, int y, int z) {
        if (y == MIN_Y) {
            return BEDROCK;
        }
        if (y < column.ground()) {
            if (y >= sediment && (surface == SAND || surface == GRAVEL)) return surface;
            if (sampler.isCave(x, y, z, column)) return CAVE_AIR;
            if (surface == GRASS && y >= column.ground() - 3) return DIRT;
            return y < 0 ? DEEPSLATE : STONE;
        }
        if (y == column.ground()) {
            return surface;
        }
        if (y <= column.water()) {
            return y == column.water() && column.waterTemperature() <= 0.0D ? ICE : WATER;
        }
        return AIR;
    }

    private static int sedimentFloor(TerrainColumns sampler, TerrainColumns.Column c, int x, int z) {
        if (!c.bank()) return c.biome() == mdh.dndclasses.worldgen.terrain.TerrainModel.Biome.DESERT
                ? c.ground() - 3 : c.ground();
        int g = Math.min(sampler.sample(x - 1, z).ground(), sampler.sample(x + 1, z).ground());
        g = Math.min(g, Math.min(sampler.sample(x, z - 1).ground(), sampler.sample(x, z + 1).ground()));
        return Math.min(g - 1, c.ground() - 3);
    }

    private static final int SNOW_NOISE_PERIOD = 653;

    private static double snowJitter(int x, int z) {
        double scale = SNOW_NOISE_PERIOD / (double) WorldTopology.DEFAULT_SIDE;
        double u = Math.floorMod(x, WorldTopology.DEFAULT_SIDE) * scale;
        double v = Math.floorMod(z, WorldTopology.DEFAULT_SIDE) * scale;
        int x0 = (int) Math.floor(u);
        int z0 = (int) Math.floor(v);
        double tx = u - x0;
        double tz = v - z0;
        double a = snowNoise(x0, z0);
        double b = snowNoise(x0 + 1, z0);
        double c = snowNoise(x0, z0 + 1);
        double d = snowNoise(x0 + 1, z0 + 1);
        double lower = a + (b - a) * tx;
        double upper = c + (d - c) * tx;
        return (lower + (upper - lower) * tz) * 2.0D - 1.0D;
    }

    private static double snowNoise(int x, int z) {
        long h = Math.floorMod(x, SNOW_NOISE_PERIOD) * 0x9E3779B97F4A7C15L
                ^ Math.floorMod(z, SNOW_NOISE_PERIOD) * 0xC2B2AE3D27D4EB4FL;
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        h ^= h >>> 31;
        return (h >>> 11) * 0x1.0p-53;
    }

    private static BlockState groundState(TerrainColumns.Column column, int x, int z) {
        if (column.bank()) {
            // Broad patches of each material, with gravel favored in cold water and uplands.
            return column.groundTemperature() + snowJitter(x * 3, z * 3) * 12 > 12 ? SAND : GRAVEL;
        }
        if (column.river() || column.ground() < SEA_LEVEL - 2) {
            return GRAVEL;
        }
        if (column.ground() < SEA_LEVEL) {
            return SAND;
        }
        double temperature = column.groundTemperature();
        if (temperature <= -0.8D) {
            return SNOW;
        }
        if (temperature < 0.3D && snowJitter(x, z) > temperature) {
            return Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, temperature < -0.4 ? 3 : 1);
        }
        return switch (column.biome()) {
            case DESERT, BEACH -> SAND;
            case MOUNTAINS -> STONE;
            default -> GRASS;
        };
    }

    public boolean isDryLand(int x, int z) {
        TerrainColumns.Column column = columns.sample(x, z);
        return column.ground() >= SEA_LEVEL && column.water() < column.ground();
    }

    @Override
    public int getBaseHeight(int x, int z, Heightmap.Types type,
                             LevelHeightAccessor level, RandomState randomState) {
        TerrainColumns sampler = columns;
        TerrainColumns.Column column = sampler.sample(x, z);
        BlockState surface = groundState(column, x, z);
        int sediment = sedimentFloor(sampler, column, x, z);
        int bottom = Math.max(MIN_Y, level.getMinBuildHeight());
        int top = Math.min(top(column), level.getMaxBuildHeight() - 1);
        for (int y = top; y >= bottom; y--) {
            if (type.isOpaque().test(blockAt(sampler, column, surface, sediment, x, y, z))) {
                return y + 1;
            }
        }
        return level.getMinBuildHeight();
    }

    @Override
    public NoiseColumn getBaseColumn(int x, int z, LevelHeightAccessor level,
                                     RandomState randomState) {
        TerrainColumns sampler = columns;
        TerrainColumns.Column column = sampler.sample(x, z);
        BlockState surface = groundState(column, x, z);
        int sediment = sedimentFloor(sampler, column, x, z);
        int bottom = Math.max(MIN_Y, level.getMinBuildHeight());
        int limit = Math.min(MIN_Y + HEIGHT, level.getMaxBuildHeight());
        BlockState[] states = new BlockState[Math.max(0, limit - bottom)];
        for (int index = 0; index < states.length; index++) {
            states[index] = blockAt(sampler, column, surface, sediment, x, bottom + index, z);
        }
        return new NoiseColumn(bottom, states);
    }

    @Override
    public void addDebugScreenInfo(java.util.List<String> lines, RandomState randomState,
                                   BlockPos pos) {
        TerrainColumns sampler = columns;
        lines.add("dndclasses terrain seed=" + sampler.seed());
        TerrainColumns.Column column = sampler.sample(pos.getX(), pos.getZ());
        lines.add("dndclasses terrain biome=" + column.biome() + " ground=" + column.ground());
    }
}
