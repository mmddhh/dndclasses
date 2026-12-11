package mdh.dndclasses.worldgen.terrain;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Samples the same terrain column for blocks, biome selection and height queries. */
public final class TerrainColumns {
    public static final int MIN_Y = -64;
    public static final int HEIGHT = 512;
    public static final int SEA_LEVEL = TerrainModel.SEA_LEVEL;

    private static final int STEP = 4;
    private static final int MAX_Y = MIN_Y + HEIGHT - 1;
    private static final int INTERVALS = HEIGHT / STEP;
    private static final WorldTopology TOPOLOGY = WorldTopology.standard();

    public record Column(int ground, int water, boolean river, TerrainModel.Biome biome,
                         double groundTemperature, double waterTemperature, boolean bank, int caveCover,
                         boolean alpineIce, int boulder, int snowLayers, boolean exposedRock) {
    }

    private static final class Cache {
        final Map<Long, double[]> profiles = boundedCache(256);
        final Map<Long, Column> columns = boundedCache(512);
    }

    private final long seed;
    private final TerrainModel model;
    private final TerrainDensity density;
    private final TerrainBiomeResolver resolver;
    private final TectonicSnapshot snapshot;
    private final TerrainStyle style;
    private final TectonicDetails details;
    private final TectonicMountains mountains;
    enum Geomorphology { LEGACY, STRUCTURE, FULL }
    private final Geomorphology geomorphology;
    private final TectonicValleys valleys;
    private final ThreadLocal<Cache> cache = ThreadLocal.withInitial(Cache::new);

    public TerrainColumns(long seed) {
        this(seed, null, Geomorphology.FULL, null, TerrainStyle.INITIAL);
    }

    public TerrainColumns(long seed, TerrainStyle style) {
        this(seed, null, Geomorphology.FULL, null, style);
    }

    TerrainColumns(long seed, TectonicSnapshot snapshot) {
        this(seed, snapshot, TerrainStyle.INITIAL);
    }

    TerrainColumns(long seed, TectonicSnapshot snapshot, TerrainStyle style) {
        this(seed, snapshot, Geomorphology.FULL,
                snapshot == null ? null : new TectonicValleys(snapshot), style);
    }

    TerrainColumns(long seed, TectonicSnapshot snapshot, Geomorphology geomorphology, TectonicValleys valleys) {
        this(seed, snapshot, geomorphology, valleys, TerrainStyle.INITIAL);
    }

    TerrainColumns(long seed, TectonicSnapshot snapshot, Geomorphology geomorphology, TectonicValleys valleys,
                   TerrainStyle style) {
        this.seed = seed;
        this.snapshot = snapshot;
        this.style = style;
        this.geomorphology = geomorphology;
        this.valleys = valleys;
        model = new TerrainModel(TOPOLOGY, seed);
        density = new TerrainDensity(TOPOLOGY, seed, style);
        resolver = new TerrainBiomeResolver(model, density);
        details = snapshot == null ? null : new TectonicDetails(snapshot, model, seed);
        mountains = snapshot == null ? null : new TectonicMountains(snapshot, seed);
    }

    public long seed() {
        return seed;
    }

    public TerrainStyle style() { return style; }

    TectonicValleys valleys() { return valleys; }

    List<TectonicRidgeLines.PeakPair> peakPairs() { return mountains.peakPairs(); }

    TectonicDetails.Features tectonicDetails(int x, int z) {
        return details.at(x, z);
    }

    public boolean isCave(int x, int y, int z, Column column) {
        return y >= MIN_Y + 7 && y <= column.ground() - column.caveCover() && density.isCave(x, y, z);
    }

    public Column sample(int x, int z) {
        int wx = TOPOLOGY.wrap(x);
        int wz = TOPOLOGY.wrap(z);
        Cache local = cache.get();
        return local.columns.computeIfAbsent(key(wx, wz), ignored -> sample(wx, wz, local));
    }

    /** Cover the exposed block face where adjacent snowy ground drops exactly one block. */
    public boolean snowStepFace(int x, int z, Column upper) {
        if (geomorphology != Geomorphology.FULL || upper.snowLayers() <= 0) return false;
        return snowyStep(upper, sample(x - 1, z)) || snowyStep(upper, sample(x + 1, z))
                || snowyStep(upper, sample(x, z - 1)) || snowyStep(upper, sample(x, z + 1));
    }

    private static boolean snowyStep(Column upper, Column lower) {
        return upper.ground() - lower.ground() == 1 && lower.snowLayers() > 0;
    }

    record SurfaceStages(double original, double shaped, double textured, double basin,
                         double cave, double finalSurface, int blocks) {}

    SurfaceStages surfaceStages(int x, int z) {
        int wx = TOPOLOGY.wrap(x), wz = TOPOLOGY.wrap(z);
        double[] stages = new double[5];
        var column = tectonicColumn(wx, wz, stages);
        return new SurfaceStages(snapshot.continuousGround(wx, wz), stages[0], stages[1], stages[2],
                stages[3], stages[4], column.ground());
    }

    private Column tectonicColumn(int x, int z, double[] stages) {
        var sample = snapshot.sample(x, z);
        double surface = sample.surfaceHeight();
        int water = sample.water();
        boolean lake = water > sample.ground() && !sample.ocean() && !sample.river();
        double biomeSurface = surface;
        double shaped = surface, textured = surface, basin = surface, cave = surface;
        double texture = 0;
        int boulder = 0;
        TerrainModel.Biome upland = null;
        boolean bank = sample.bank(), mouth = false, fault = false, alpine = false;
        boolean riftFloor = false;
        boolean legacy = geomorphology == Geomorphology.LEGACY;
        boolean detail = geomorphology != Geomorphology.STRUCTURE;
        if (water < surface && (!bank || sample.buffer() > 0)) {
            var features = bank || !detail ? null : details.at(x, z);
            double original = snapshot.continuousGround(x, z);
            TectonicMountains.Slope slope = null;
            if (original > TectonicMountains.MOUNTAIN_START) {
                slope = mountains.mountainSlope(x, z, original, snapshot, legacy);
                double mountain = legacy ? slope.height() : mountains.rangeHeight(slope.height(), original);
                surface += (mountain - original) * sample.buffer();
                alpine = true;
                upland = TerrainModel.Biome.MOUNTAINS;
            } else if (original >= TectonicMountains.HILL_START) {
                if (legacy) surface += (mountains.uplandElevation(x, z, original) - original) * sample.buffer();
                upland = original >= TectonicMountains.PLATEAU_START
                        ? TerrainModel.Biome.PLATEAU : TerrainModel.Biome.HILLS;
            }
            if (!legacy && !bank) {
                double foothill = mountains.foothill(x, z, original);
                double adjustment = mountains.slopeAdjustment(x, z, original, snapshot);
                double mountainBlend = Math.min(1, Math.max(0, (original - TectonicMountains.MOUNTAIN_START) / 8));
                double crestProtection = slope == null ? 1
                        : 1 - mountainBlend * (1 - Math.max(0.15, slope.textureWeight()));
                surface += (foothill + adjustment * crestProtection) * sample.buffer();
            }
            double valleyCut = 0;
            if (!legacy && !bank && sample.riverClearance() > 0) {
                valleyCut = valleys.cut(x, z, surface) * Math.min(sample.riverClearance(), sample.buffer());
                surface -= valleyCut;
            }
            if (detail && slope != null) {
                texture = mountains.rockTexture(x, z, slope, snapshot) * sample.buffer()
                        * (legacy ? 1 : 0.38 / (1 + valleyCut / 5));
            }
            shaped = surface;
            textured = shaped + texture;
            // Fade the existing detail toward the lake instead of building a second rim.
            double wall = texture == 0 ? 0 : snapshot.alpineBasinWall(x, z, shaped);
            surface = basin = shaped + texture * (1 - wall);
            biomeSurface = surface;
            double chasm = sample.buffer() > 0 ? snapshot.chasmWeight(x, z) * sample.buffer() : 0;
            var rift = snapshot.rift(x, z, legacy);
            double riftBlend = rift.strength() > 0 ? rift.strength() * sample.buffer() * snapshot.riftWaterBuffer(x, z) : 0;
            int stone = features == null || features.boulder() == null ? 0 : features.boulder().relief(x, z);
            if (detail && !bank && !alpine && chasm == 0 && riftBlend == 0 && stone == 0 && surface >= SEA_LEVEL + 32) {
                double blend = density.caveMouthWeight(x, z);
                if (blend > 0 && !snapshot.nearSurfaceWater(x, z)) {
                    int top = (int) Math.round(surface), floor = top;
                    while (floor > top - 12 && density.isCave(x, floor, z)) floor--;
                    double t = Math.min(1, (surface - SEA_LEVEL - 32) / 8);
                    double opening = blend * t * t * (3 - 2 * t);
                    surface -= (top - floor) * opening;
                    mouth = floor < top && opening >= 0.95;
                }
            }
            cave = surface;
            if (features != null && features.pond() != null) {
                var pond = features.pond();
                int depth = pond.depth(x, z);
                if (depth != 0) {
                    water = pond.water();
                    surface = Math.min(surface, water - depth);
                    bank = true;
                } else if (pond.distance(x, z) < 1.4) bank = true;
            }
            if (!bank && riftBlend > 0) {
                double floor = Math.max(SEA_LEVEL + 2, snapshot.continuousGround(rift.axisX(), rift.axisZ()) - rift.depth());
                surface -= Math.max(0, surface - floor) * riftBlend;
                biomeSurface = surface;
                riftFloor = riftBlend > 0.5;
                if (surface <= TectonicMountains.MOUNTAIN_START) alpine = false;
            }
            if (!bank && chasm > 0) {
                if (features != null && features.pond() != null) {
                    chasm *= Math.max(0, Math.min(1, (features.pond().distance(x, z) - 1.4) / 2));
                }
                surface -= Math.max(0, surface - TectonicSnapshot.CHASM_FLOOR) * chasm;
                fault = chasm > 0;
            }
            if (!bank && !fault && !alpine) {
                boulder = stone;
                surface += boulder;
            }
        }
        if (water < surface && sample.riverClearance() > 0) {
            surface = snapshot.lakeShoreElevation(x, z, surface, sample.riverClearance());
            biomeSurface = surface;
        }
        int ground = (int) Math.round(surface), biomeGround = (int) Math.round(biomeSurface);
        if (stages != null) {
            stages[0] = shaped; stages[1] = textured; stages[2] = basin;
            stages[3] = cave; stages[4] = surface;
        }
        double lowland = model.temperature(x, z, SEA_LEVEL);
        double temperature = snowTemperature(lowland, fault ? biomeSurface : surface);
        int snow = 0;
        boolean ice = false;
        if (detail && temperature < 1.8 && water < ground && !bank && !fault && boulder == 0) {
            var snowCover = mountains.snowCover(x, z, temperature, alpine, snapshot, legacy);
            snow = snowCover.layers();
            ice = alpine && ground >= 195 && snowCover.ice();
            if (ice) snow = 0;
        }
        double humidity = !sample.ocean() && !lake && !sample.river()
                ? model.tectonicHumidity(x, z, biomeGround, snapshot) : 0;
        TerrainModel.Biome biome = sample.ocean() ? TerrainModel.Biome.OCEAN
                : lake || sample.river() ? TerrainModel.Biome.RIVER
                : upland != null && (!riftFloor || riftBiome(upland, ground)) ? upland
                : lowland <= -2.5 ? TerrainModel.Biome.TUNDRA
                : lowland > 17 && humidity < 0.32 ? TerrainModel.Biome.DESERT
                : humidity > 0.55 ? TerrainModel.Biome.FOREST : TerrainModel.Biome.PLAINS;
        boolean exposedRock = false;
        if (biome == TerrainModel.Biome.MOUNTAINS) {
            double rise = surface - snapshot.continuousGround(x, z);
            double gx = snapshot.continuousGround(x + 8, z) - snapshot.continuousGround(x - 8, z);
            double gz = snapshot.continuousGround(x, z + 8) - snapshot.continuousGround(x, z - 8);
            exposedRock = legacy || fault || rise > 18 || ground >= 192 || Math.hypot(gx, gz) > 8;
        }
        return new Column(ground, water, sample.river(), biome, temperature,
                water > ground ? snowTemperature(lowland, water) : 0, bank,
                bank || fault ? HEIGHT : water > ground ? 14 : mouth ? 1 : 6 + boulder, ice, boulder, snow, exposedRock);
    }

    private static boolean riftBiome(TerrainModel.Biome biome, int ground) {
        return switch (biome) {
            case MOUNTAINS -> ground > TectonicMountains.MOUNTAIN_START;
            case PLATEAU -> ground >= TectonicMountains.PLATEAU_START;
            case HILLS -> ground >= TectonicMountains.HILL_START;
            default -> true;
        };
    }

    private Column sample(int x, int z, Cache local) {
        if (snapshot != null) {
            Column column = tectonicColumn(x, z, null);
            return style == TerrainStyle.COASTAL_WALK && seed == CoastalLandscape.SEED
                    ? CoastalLandscape.shape(x, z, column, mountains) : column;
        }
        int ground = surface(x, z, local);
        int water = ground < SEA_LEVEL ? SEA_LEVEL : MIN_Y - 1;
        RegionalHydrology.Hit hit = RegionalHydrology.hit(x, z, seed, ground, style);
        if (hit != null && hit.lake()) water = Math.max(water, hit.waterLevel());
        boolean river = hit != null && !hit.lake()
                && (ground >= SEA_LEVEL || hit.waterLevel() > SEA_LEVEL);
        if (river) {
            water = hit.waterLevel();
            double across = Math.min(1.0D, hit.distance() * 2.0D / hit.widthBlocks());
            int depth = 2 + (int) Math.round((1.0D - across * across) * Math.min(5, hit.widthBlocks() / 8));
            ground = Math.min(ground, water - depth);
        }
        TerrainModel.Biome biome = style == TerrainStyle.DRAGON
                ? dragonBiome(x, z, ground, river, water) : resolver.biomeAt(x, z, ground);
        return new Column(ground, water, river, biome, model.temperature(x, z, ground),
                water > ground ? model.temperature(x, z, water) : 0.0D, false, water > ground ? 14 : 6,
                false, 0, -1, biome == TerrainModel.Biome.MOUNTAINS);
    }

    private TerrainModel.Biome dragonBiome(int x, int z, int ground, boolean river, int water) {
        if (water > ground && ground < SEA_LEVEL) return TerrainModel.Biome.OCEAN;
        if (river || water > ground) return TerrainModel.Biome.RIVER;
        if (ground >= 185) return TerrainModel.Biome.MOUNTAINS;
        if (ground >= 145) return TerrainModel.Biome.PLATEAU;
        if (ground >= 105) return TerrainModel.Biome.HILLS;
        double temperature = model.temperature(x, z, ground);
        double humidity = model.humidity(x, z);
        if (temperature < -2.5) return TerrainModel.Biome.TUNDRA;
        if (temperature > 17 && humidity < 0.32) return TerrainModel.Biome.DESERT;
        if (humidity > 0.55) return TerrainModel.Biome.FOREST;
        return TerrainModel.Biome.PLAINS;
    }

    private static double snowTemperature(double seaTemperature, double y) {
        // Low elevations use regional climate. The alpine lapse rate begins above the foothills.
        return seaTemperature + 2.5 - Math.max(0, y - SEA_LEVEL - 36) * 0.083;
    }

    private int surface(int x, int z, Cache local) {
        int x0 = x - x % STEP;
        int z0 = z - z % STEP;
        double tx = (x - x0) / (double) STEP;
        double tz = (z - z0) / (double) STEP;
        double[] a = profile(x0, z0, local);
        double[] b = tx == 0.0D ? a : profile(x0 + STEP, z0, local);
        double[] c = tz == 0.0D ? a : profile(x0, z0 + STEP, local);
        double[] d = tz == 0.0D ? b : tx == 0.0D ? c : profile(x0 + STEP, z0 + STEP, local);
        double upper = blend(a, b, c, d, INTERVALS, tx, tz);
        for (int i = INTERVALS - 1; i >= 0; i--) {
            double lower = blend(a, b, c, d, i, tx, tz);
            if (upper > 0.0D || lower > 0.0D) {
                // The upper endpoint was checked in the previous interval (or lies above MAX_Y).
                for (int offset = STEP - 1; offset >= 0; offset--) {
                    if (lerp(lower, upper, offset / (double) STEP) > 0.0D) {
                        return MIN_Y + i * STEP + offset;
                    }
                }
            }
            upper = lower;
        }
        return MIN_Y;
    }

    private double[] profile(int x, int z, Cache local) {
        int wx = TOPOLOGY.wrap(x);
        int wz = TOPOLOGY.wrap(z);
        return local.profiles.computeIfAbsent(key(wx, wz), ignored -> {
            double[] values = new double[INTERVALS + 1];
            for (int i = 0; i < values.length; i++) {
                values[i] = density.density(wx, Math.min(MAX_Y, MIN_Y + i * STEP), wz);
            }
            return values;
        });
    }

    private static double blend(double[] a, double[] b, double[] c, double[] d,
                                int y, double tx, double tz) {
        return lerp(lerp(a[y], b[y], tx), lerp(c[y], d[y], tx), tz);
    }

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    private static long key(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    private static <V> Map<Long, V> boundedCache(int limit) {
        return new LinkedHashMap<>(16, 0.75F, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Long, V> eldest) {
                return size() > limit;
            }
        };
    }
}
