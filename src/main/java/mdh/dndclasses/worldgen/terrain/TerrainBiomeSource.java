package mdh.dndclasses.worldgen.terrain;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;

import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/** Biome source backed by the same TerrainDensity surface used for blocks. */
public final class TerrainBiomeSource extends BiomeSource {

    public static final Codec<TerrainBiomeSource> CODEC = RecordCodecBuilder.create(instance ->
            instance.group(
                    Codec.LONG.optionalFieldOf("seed", 12_345L).forGetter(source -> source.columns.seed()),
                    Codec.STRING.optionalFieldOf("tectonic_snapshot").forGetter(source -> source.snapshot),
                    Codec.STRING.optionalFieldOf("terrain_mode", "initial").forGetter(source -> source.style.id())
            ).apply(instance, TerrainBiomeSource::new));

    private static volatile Map<TerrainModel.Biome, Holder<Biome>> holders = Map.of();
    private static volatile Holder<Biome> fallback;
    private static volatile Holder<Biome> uplandMeadow;

    private volatile TerrainColumns columns;
    private final Optional<String> snapshot;
    private final TerrainStyle style;

    public TerrainBiomeSource(long seed) {
        this(seed, Optional.empty(), "initial");
    }

    private TerrainBiomeSource(long seed, Optional<String> snapshot, String style) {
        this.style = TerrainStyle.parse(style);
        this.snapshot = snapshot;
        columns = snapshot.isPresent() && !usesWorldSeed()
                ? new TerrainColumns(7, TectonicSnapshot.load(snapshot.get()))
                : new TerrainColumns(seed, this.style);
    }

    public boolean usesSnapshot() { return snapshot.isPresent(); }
    public TerrainStyle style() { return style; }

    public boolean usesWorldSeed() { return snapshot.filter(TectonicSnapshot.GENERATED::equals).isPresent(); }

    public TerrainColumns bindWorld(long seed, java.nio.file.Path saveRoot) {
        if (usesWorldSeed()) {
            TectonicSnapshot map = TectonicSnapshot.loadOrGenerate(saveRoot, seed);
            columns = new TerrainColumns(seed, map, style);
            if (style != TerrainStyle.COASTAL_WALK) TectonicWorldAtlas.schedule(saveRoot, seed, map);
        } else if (style == TerrainStyle.DRAGON) {
            columns = columnsForSeed(seed);
            DragonTerrainAtlas.schedule(saveRoot, seed);
        }
        return columnsForSeed(seed);
    }

    public TerrainColumns columnsForSeed(long seed) {
        if (snapshot.isEmpty() && seed != columns.seed()) {
            columns = new TerrainColumns(seed, style);
        }
        return columns;
    }

    public static void install(RegistryAccess access) {
        Registry<Biome> registry = access.registryOrThrow(Registries.BIOME);
        EnumMap<TerrainModel.Biome, Holder<Biome>> map = new EnumMap<>(TerrainModel.Biome.class);
        map.put(TerrainModel.Biome.OCEAN, holder(registry, "ocean"));
        map.put(TerrainModel.Biome.RIVER, holder(registry, "river"));
        map.put(TerrainModel.Biome.BEACH, holder(registry, "beach"));
        map.put(TerrainModel.Biome.TUNDRA, holder(registry, "snowy_plains"));
        map.put(TerrainModel.Biome.TAIGA, holder(registry, "taiga"));
        map.put(TerrainModel.Biome.FOREST, holder(registry, "forest"));
        map.put(TerrainModel.Biome.PLAINS, holder(registry, "plains"));
        map.put(TerrainModel.Biome.SAVANNA, holder(registry, "savanna"));
        map.put(TerrainModel.Biome.JUNGLE, holder(registry, "jungle"));
        map.put(TerrainModel.Biome.SWAMP, holder(registry, "swamp"));
        map.put(TerrainModel.Biome.DESERT, holder(registry, "desert"));
        map.put(TerrainModel.Biome.HILLS, holder(registry, "windswept_hills"));
        map.put(TerrainModel.Biome.PLATEAU, map.get(TerrainModel.Biome.HILLS));
        map.put(TerrainModel.Biome.MOUNTAINS, holder(registry, "jagged_peaks"));
        holders = Map.copyOf(map);
        fallback = holder(registry, "plains");
        uplandMeadow = holder(registry, "meadow");
    }

    private static Holder<Biome> holder(Registry<Biome> registry, String path) {
        return registry.getHolderOrThrow(ResourceKey.create(Registries.BIOME,
                new ResourceLocation(path)));
    }

    @Override
    protected Codec<? extends BiomeSource> codec() {
        return CODEC;
    }

    @Override
    protected Stream<Holder<Biome>> collectPossibleBiomes() {
        var installed = holders.values().stream().distinct();
        return usesSnapshot() && uplandMeadow != null ? Stream.concat(installed, Stream.of(uplandMeadow)) : installed;
    }

    @Override
    public Holder<Biome> getNoiseBiome(int quartX, int quartY, int quartZ,
                                       Climate.Sampler sampler) {
        int x = quartX << 2;
        int z = quartZ << 2;
        TerrainColumns.Column column = columns.sample(x, z);
        if (usesSnapshot() && column.biome() == TerrainModel.Biome.HILLS && uplandMeadow != null) return uplandMeadow;
        Holder<Biome> holder = holders.get(column.river() ? TerrainModel.Biome.RIVER : column.biome());
        return holder != null ? holder : fallback;
    }
}
