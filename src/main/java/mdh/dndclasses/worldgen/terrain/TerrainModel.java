package mdh.dndclasses.worldgen.terrain;

import java.util.Random;

/**
 * Pure-Java fantasy terrain model. Every noise lattice is periodic in both axes, so the same
 * functions can later be used by a wrapped chunk generator and by the coarse habitability sampler.
 */
public final class TerrainModel {

    public static final int SEA_LEVEL = 63;
    public static final int MIN_Y = -64;
    public static final int MAX_Y = 448;

    private final WorldTopology topology;
    private final long seed;
    private final TileableNoise continent;
    private final TileableNoise superContinent;
    private final TileableNoise continentDetail;
    private final TileableNoise detail;
    private final TileableNoise microDetail;
    private final TileableNoise roughDetail;
    private final TileableNoise localDetail;
    private final TileableNoise tinyDetail;
    private final TileableNoise ridgeNoise;
    private final TileableNoise warpNoise;
    private final TileableNoise coastNoise;
    private final TileableNoise temperatureNoise;
    private final TileableNoise humidityNoise;

    public TerrainModel(WorldTopology topology, long seed) {
        this.topology = topology;
        this.seed = seed;
        this.continent = new TileableNoise(seed ^ 0x1111L, topology, 11);
        this.superContinent = new TileableNoise(seed ^ 0x9999L, topology, 5);
        this.continentDetail = new TileableNoise(seed ^ 0x7777L, topology, 19);
        this.detail = new TileableNoise(seed ^ 0x2222L, topology, 17);
        this.microDetail = new TileableNoise(seed ^ 0xAAAAL, topology, 512);
        this.roughDetail = new TileableNoise(seed ^ 0xBBBBL, topology, 128);
        this.localDetail = new TileableNoise(seed ^ 0xCCCCL, topology, 4096);
        this.tinyDetail = new TileableNoise(seed ^ 0xDDDDL, topology, 2048);
        this.ridgeNoise = new TileableNoise(seed ^ 0x3333L, topology, 37);
        this.warpNoise = new TileableNoise(seed ^ 0x6666L, topology, 5);
        this.coastNoise = new TileableNoise(seed ^ 0x8888L, topology, 53);
        this.temperatureNoise = new TileableNoise(seed ^ 0x4444L, topology, 11);
        this.humidityNoise = new TileableNoise(seed ^ 0x5555L, topology, 17);
    }

    public WorldTopology topology() {
        return topology;
    }

    public long seed() {
        return seed;
    }

    /** Approximate surface height in blocks, including ocean depth and mountain ridges. */
    public int height(int x, int z) {
        int wx = topology.wrap(x);
        int wz = topology.wrap(z);
        double warpX = (warpNoise.sample(wx, wz) - 0.5D) * 900.0D
                + (coastNoise.sample(wx, wz) - 0.5D) * 900.0D;
        double warpZ = (warpNoise.sample(wx + 3_731, wz - 1_919) - 0.5D) * 900.0D
                + (coastNoise.sample(wx - 2_111, wz + 4_013) - 0.5D) * 900.0D;
        int sampledX = topology.wrap((int) Math.round(wx + warpX));
        int sampledZ = topology.wrap((int) Math.round(wz + warpZ));

        double broad = superContinent.sample(sampledX, sampledZ) * 0.58D
                + continent.sample(sampledX, sampledZ) * 0.42D;
        broad += (continentDetail.sample(sampledX, sampledZ) - 0.5D) * 0.20D;
        double fine = detail.sample(wx, wz);
        double micro = microDetail.sample(wx, wz);
        double rough = roughDetail.sample(wx, wz);
        double local = localDetail.sample(wx, wz);
        double tiny = tinyDetail.sample(wx, wz);
        double ridge = 1.0D - Math.abs(ridgeNoise.sample(sampledX, sampledZ) * 2.0D - 1.0D);

        double seaThreshold = 0.46D;
        if (broad < seaThreshold) {
            // Ocean floor: shallow shelf near the coast, then a deeper basin.
            double depth = (seaThreshold - broad) * 240.0D
                    + Math.max(0.0D, 0.55D - broad) * 80.0D
                    + (fine - 0.5D) * 18.0D
                    + (micro - 0.5D) * 6.0D
                    + (local - 0.5D) * 4.0D;
            return (int) Math.max(MIN_Y + 4, Math.round(SEA_LEVEL - depth));
        }

        double base = SEA_LEVEL + (broad - seaThreshold) * 165.0D;
        double mountainMask = smoothstep(0.55D, 0.78D, broad);
        double roughness = (fine - 0.5D) * 34.0D
                + (micro - 0.5D) * 16.0D
                + (rough - 0.5D) * 9.0D
                + (local - 0.5D) * 6.0D * mountainMask
                + (tiny - 0.5D) * 3.0D * mountainMask;
        double coastRoughness = 0.0D;
        if (broad < seaThreshold + 0.08D) {
            coastRoughness = (coastNoise.sample(wx, wz) - 0.5D) * 22.0D;
        }
        double mountain = Math.pow(Math.max(0.0D, ridge), 2.2D) * 210.0D * mountainMask;
        double value = base + roughness + coastRoughness + mountain;
        return (int) Math.max(SEA_LEVEL + 1, Math.min(MAX_Y - 8, Math.round(value)));
    }

    public boolean water(int x, int z) {
        return height(x, z) <= SEA_LEVEL;
    }

    /** Low-frequency continental height, without local detail or ridges. Used for landform zoning. */
    public int regionalHeight(int x, int z) {
        int wx = topology.wrap(x);
        int wz = topology.wrap(z);
        double warpX = (warpNoise.sample(wx, wz) - 0.5D) * 900.0D
                + (coastNoise.sample(wx, wz) - 0.5D) * 900.0D;
        double warpZ = (warpNoise.sample(wx + 3_731, wz - 1_919) - 0.5D) * 900.0D
                + (coastNoise.sample(wx - 2_111, wz + 4_013) - 0.5D) * 900.0D;
        int sampledX = topology.wrap((int) Math.round(wx + warpX));
        int sampledZ = topology.wrap((int) Math.round(wz + warpZ));
        double broad = superContinent.sample(sampledX, sampledZ) * 0.58D
                + continent.sample(sampledX, sampledZ) * 0.42D;
        broad += (continentDetail.sample(sampledX, sampledZ) - 0.5D) * 0.20D;
        double seaThreshold = 0.46D;
        if (broad < seaThreshold) {
            return SEA_LEVEL - 1;
        }
        return (int) Math.max(SEA_LEVEL + 1,
                Math.min(MAX_Y - 8, Math.round(SEA_LEVEL + (broad - seaThreshold) * 165.0D)));
    }

    /**
     * Folded latitude in centered coordinates: 0 at (0,0) south pole and at the z=±half seam
     * north pole, 1 at the two symmetric equators z=±half/2.
     */
    public double latitude(int z) {
        double centered = topology.center(z) / (topology.sideBlocks() / 2.0D);
        return Math.abs(Math.sin(Math.PI * centered));
    }

    public double temperature(int x, int z) {
        return temperature(x, z, height(x, z));
    }

    public double temperature(int x, int z, int height) {
        double latitude = latitude(z);
        double altitude = Math.max(0, height - SEA_LEVEL) * 0.018D;
        double noise = (temperatureNoise.sample(topology.wrap(x), topology.wrap(z)) - 0.5D) * 3.0D;
        return -8.0D + 32.0D * latitude - altitude + noise;
    }

    public double humidity(int x, int z) {
        return humidity(x, z, height(x, z));
    }

    public double humidity(int x, int z, int height) {
        double noise = humidityNoise.sample(topology.wrap(x), topology.wrap(z));
        double coast = 0.0D;
        for (int[] dir : new int[][]{{64, 0}, {-64, 0}, {0, 64}, {0, -64}}) {
            if (height(x + dir[0], z + dir[1]) <= SEA_LEVEL) {
                coast = 0.18D;
                break;
            }
        }
        // Prevailing wind belts: tropical easterlies, mid-latitude westerlies, polar easterlies.
        boolean easterly = latitude(z) > 0.72D || latitude(z) < 0.28D;
        int windSign = easterly ? 1 : -1;
        int upwind = height(x + windSign * 96, z);
        int downwind = height(x - windSign * 96, z);
        double rainShadow = clamp((upwind - height) / 320.0D, 0.0D, 0.30D);
        double windward = clamp((height - downwind) / 420.0D, 0.0D, 0.10D);
        // The tropical monsoon adds moisture on the summer hemisphere side of the equator.
        double monsoon = latitude(z) > 0.55D ? 0.05D : 0.0D;
        double altitudeDry = Math.max(0, height - SEA_LEVEL) * 0.0015D;
        return clamp(noise + coast + windward + monsoon - rainShadow - altitudeDry, 0.0D, 1.0D);
    }

    double tectonicHumidity(int x, int z, int height, TectonicSnapshot map) {
        double lat = latitude(z);
        int wind = lat < 0.28 || lat > 0.72 ? 1 : -1;
        int upwind = map.naturalGround(x + wind * 160, z);
        int downwind = map.naturalGround(x - wind * 160, z);
        return clamp(humidityNoise.sample(x, z) + (lat > 0.55 ? 0.05 : 0)
                + (Math.min(upwind, downwind) <= SEA_LEVEL ? 0.13 : 0)
                + clamp((height - downwind) / 420.0, 0, 0.10)
                - clamp((upwind - height) / 320.0, 0, 0.30)
                - Math.max(0, height - SEA_LEVEL) * 0.0015, 0, 1);
    }

    public Biome biome(int x, int z) {
        return biome(x, z, height(x, z), TerrainLandform.Type.PLAINS);
    }

    public Biome biome(int x, int z, int height) {
        return biome(x, z, height, TerrainLandform.Type.PLAINS);
    }

    /**
     * Biome is an ecological classification, not an elevation band. The landform decides whether
     * this is a mountain/hill, while climate decides the vegetation on plains, plateaus and basins.
     */
    public Biome biome(int x, int z, int height, TerrainLandform.Type landform) {
        if (height <= SEA_LEVEL || landform == TerrainLandform.Type.OCEAN) {
            return Biome.OCEAN;
        }
        if (height <= SEA_LEVEL + 2 && nearWater(x, z)) {
            return Biome.BEACH;
        }
        if (landform == TerrainLandform.Type.MOUNTAINS) {
            return Biome.MOUNTAINS;
        }
        if (landform == TerrainLandform.Type.HILLS) {
            return Biome.HILLS;
        }
        double temperature = temperature(x, z, height);
        double humidity = humidity(x, z, height);
        if (temperature < -5.0D) {
            return Biome.TUNDRA;
        }
        if (temperature > 20.0D && humidity < 0.28D) {
            return Biome.DESERT;
        }
        if (temperature > 22.0D && humidity > 0.65D) {
            return Biome.JUNGLE;
        }
        if (temperature > 18.0D && humidity < 0.40D) {
            return Biome.SAVANNA;
        }
        if (temperature < 8.0D) {
            return Biome.TAIGA;
        }
        if (landform == TerrainLandform.Type.BASIN
                && humidity > 0.62D && height < SEA_LEVEL + 24) {
            return Biome.SWAMP;
        }
        return humidity > 0.48D ? Biome.FOREST : Biome.PLAINS;
    }

    /** True only within a short distance of an actual water body, not every low plain. */
    private boolean nearWater(int x, int z) {
        for (int distance : new int[]{16, 32, 64}) {
            for (int[] dir : new int[][]{{distance, 0}, {-distance, 0}, {0, distance}, {0, -distance}}) {
                if (height(x + dir[0], z + dir[1]) <= SEA_LEVEL) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Biome-specific contribution to habitability, roughly in [-0.3, 0.25]. */
    public static double biomeScore(Biome biome) {
        return switch (biome) {
            case FOREST -> 0.20D;
            case PLAINS -> 0.15D;
            case SAVANNA -> 0.10D;
            case JUNGLE -> 0.05D;
            case TAIGA -> 0.02D;
            case SWAMP -> -0.05D;
            case BEACH -> -0.05D;
            case HILLS, PLATEAU -> 0.00D;
            case TUNDRA -> -0.15D;
            case MOUNTAINS -> -0.18D;
            case DESERT -> -0.25D;
            case OCEAN, RIVER -> -1.00D;
        };
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private static double smoothstep(double edge0, double edge1, double value) {
        double t = clamp((value - edge0) / (edge1 - edge0), 0.0D, 1.0D);
        return t * t * (3.0D - 2.0D * t);
    }

    public enum Biome {
        OCEAN,
        BEACH,
        TUNDRA,
        TAIGA,
        FOREST,
        PLAINS,
        SAVANNA,
        JUNGLE,
        SWAMP,
        DESERT,
        HILLS,
        MOUNTAINS,
        RIVER,
        PLATEAU
    }

    /**
     * Periodic value noise. The lattice wraps every {@code period} cells; because the sample
     * coordinate is scaled by {@code period / sideBlocks}, the field is seamless in both axes.
     */
    private static final class TileableNoise {
        private final long seed;
        private final int period;
        private final double scale;

        private TileableNoise(long seed, WorldTopology topology, int period) {
            this.seed = seed;
            this.period = period;
            this.scale = period / (double) topology.sideBlocks();
        }

        private double sample(int x, int z) {
            double u = x * scale;
            double v = z * scale;
            int x0 = (int) Math.floor(u);
            int z0 = (int) Math.floor(v);
            double tx = smooth(u - x0);
            double tz = smooth(v - z0);
            double a = value(x0, z0);
            double b = value(x0 + 1, z0);
            double c = value(x0, z0 + 1);
            double d = value(x0 + 1, z0 + 1);
            return lerp(lerp(a, b, tx), lerp(c, d, tx), tz);
        }

        private double value(int x, int z) {
            long hash = seed;
            hash ^= (long) Math.floorMod(x, period) * 0x9E3779B97F4A7C15L;
            hash ^= (long) Math.floorMod(z, period) * 0xC2B2AE3D27D4EB4FL;
            hash = (hash ^ (hash >>> 30)) * 0xBF58476D1CE4E5B9L;
            hash = (hash ^ (hash >>> 27)) * 0x94D049BB133111EBL;
            hash ^= hash >>> 31;
            return (hash >>> 11) * 0x1.0p-53;
        }

        private static double smooth(double t) {
            return t * t * (3.0D - 2.0D * t);
        }

        private static double lerp(double a, double b, double t) {
            return a + (b - a) * t;
        }
    }
}
