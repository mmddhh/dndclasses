package mdh.dndclasses.worldgen.terrain;

/**
 * 3D terrain density using periodic gradient noise. Clean-room implementation of broad continental
 * mass, erosion and ridged mountains; no third-party source code is copied.
 */
public final class TerrainDensity {

    private static final int SEA_LEVEL = 63;
    private static final int MIN_Y = -64;
    private static final int MAX_Y = 447;

    private static final int[][] GRADIENTS_2 = {
            {1, 0}, {-1, 0}, {0, 1}, {0, -1},
            {1, 1}, {-1, 1}, {1, -1}, {-1, -1}
    };
    private static final int[][] GRADIENTS_3 = {
            {1, 1, 0}, {-1, 1, 0}, {1, -1, 0}, {-1, -1, 0},
            {1, 0, 1}, {-1, 0, 1}, {1, 0, -1}, {-1, 0, -1},
            {0, 1, 1}, {0, -1, 1}, {0, 1, -1}, {0, -1, -1}
    };

    private final WorldTopology topology;
    private final long seed;
    private final int side;
    private final TerrainModel continent;
    private final TerrainLandform landform;
    private final DragonTerrain dragonTerrain;
    private final ThreadLocal<ColumnCache> columnCache = ThreadLocal.withInitial(ColumnCache::new);

    private static final class ColumnCache {
        int x = Integer.MIN_VALUE;
        int z = Integer.MIN_VALUE;
        double targetHeight;
        double roughness;
    }

    public TerrainDensity(WorldTopology topology, long seed) {
        this(topology, seed, TerrainStyle.INITIAL);
    }

    public TerrainDensity(WorldTopology topology, long seed, TerrainStyle style) {
        this.topology = topology;
        this.seed = seed;
        this.side = topology.sideBlocks();
        this.continent = new TerrainModel(topology, seed);
        this.landform = new TerrainLandform(continent);
        this.dragonTerrain = style == TerrainStyle.DRAGON ? new DragonTerrain(topology, seed) : null;
    }

    /** Positive is solid, negative is air or water. */
    public double density(int x, int y, int z) {
        int wx = topology.wrap(x);
        int wz = topology.wrap(z);

        // 2D landform target biases the density; the actual surface still comes from 3D noise.
        ColumnCache column = columnCache.get();
        if (column.x != x || column.z != z) {
            column.x = x;
            column.z = z;
            column.targetHeight = dragonTerrain == null
                    ? landform.targetHeight(x, z) : dragonTerrain.height(x, z);
            column.roughness = dragonTerrain == null ? landform.roughness(x, z) : 1.0D;
        }
        if (dragonTerrain != null) {
            double broad = gradient3(wx, y, wz, 640, 0x647261676f6eL) * 0.11D;
            double detail = gradient3(wx + 1_219, y * 1.3D, wz - 2_731, 144, 0x64657461696cL) * 0.035D;
            return (column.targetHeight - y) / 10.0D + broad + detail;
        }
        double landDetail = smoothstep(SEA_LEVEL - 24.0D, SEA_LEVEL + 8.0D, column.targetHeight);
        double formRoughness = column.roughness;

        double warpX = gradient2(wx, wz, 48, 0x51ED270BL) * 260.0D;
        double warpZ = gradient2(wx + 3_177, wz - 7_133, 48, 0x6A09E667L) * 260.0D;
        double warpY = gradient3(wx, y, wz, 64, 0xBB67AE85L) * 36.0D;
        double px = wx + warpX;
        double py = y + warpY;
        double pz = wz + warpZ;

        double broad = (fbm3(px, py, pz, 24, 4, 0x243F6A88L) - 0.5D) * 2.0D;
        double detail = (fbm3(px + 1_219, py * 1.35D, pz - 2_731, 96, 4, 0x85A308D3L) - 0.5D) * 2.0D;
        double fine = (fbm3(px - 7_133, py * 1.8D, pz + 3_177, 512, 3, 0x9B05688CL) - 0.5D) * 2.0D;
        double micro = gradient3(px + 5_003, py * 2.1D, pz - 6_007, 2048, 0x1F83D9ABL);
        double ridge = ridged3(px, py, pz, 220, 3, 0x13198A2EL);

        // The mountain field gets its own warp, otherwise high peaks fall back to closed rings.
        double mountainWarpX = gradient2(px, pz, 32, 0x3C6EF372L) * 150.0D;
        double mountainWarpZ = gradient2(px + 4_091, pz - 2_237, 32, 0xA54FF53AL) * 150.0D;
        double mx = px + mountainWarpX;
        double mz = pz + mountainWarpZ;
        double belt = ridge2(mx, mz, 18, 0x9E3779B1L);
        double mountain = smoothstep(0.38D, 0.72D, belt) * (0.35D + ridge * 0.65D);

        // A second, finer ridge network is subtracted to cut V-shaped tributary valleys.
        double tributary = ridge2(mx + 2_113, mz - 4_127, 64, 0x7F4A7C15L);
        double valley = smoothstep(0.78D, 0.97D, tributary);

        double vertical = (column.targetHeight - y) / 96.0D;
        return vertical

                + broad * (0.20D + 0.45D * landDetail) * formRoughness
                + detail * (0.10D + 0.16D * landDetail) * formRoughness
                + fine * 0.38D * formRoughness
                + micro * 0.12D * formRoughness
                + landDetail * ridge * ridge * 0.40D * (0.45D + 0.55D * (detail * 0.5D + 0.5D))
                        * formRoughness
                + landDetail * mountain * 0.38D * formRoughness
                - landDetail * valley * 0.42D * formRoughness;
    }

    private double ridge2(double x, double z, int period, long salt) {
        double n = Math.max(-1.0D, Math.min(1.0D, gradient2(x, z, period, salt)));
        return 1.0D - Math.abs(n);
    }

    private static double smoothstep(double edge0, double edge1, double value) {
        double t = clamp((value - edge0) / (edge1 - edge0), 0.0D, 1.0D);
        return t * t * (3.0D - 2.0D * t);
    }

    /** Highest solid block at a column, used by the adapter and by land-spawn selection. */
    public int surfaceHeight(int x, int z) {
        for (int y = MAX_Y; y >= MIN_Y; y -= 4) {
            if (density(x, y, z) > 0.0D) {
                for (int yy = Math.min(MAX_Y, y + 3); yy >= y; yy--) {
                    if (density(x, yy, z) > 0.0D) {
                        return yy;
                    }
                }
            }
        }
        return MIN_Y;
    }

    public boolean isLand(int x, int z) {
        return surfaceHeight(x, z) >= SEA_LEVEL + 2;
    }

    public boolean isCave(int x, int y, int z) {
        // Intersections of two independent 3D fields make passages, rather than stacked voids.
        double a = gradient3(x, y * 1.6D, z, 1050, 0x3665B91FL);
        if (a * a < 0.014D) {
            double b = gradient3(x + 127, y * 1.6D - 51, z - 93, 1170, 0x43DD7831L);
            if (a * a + b * b < 0.014D) return true;
        }
        return y < 48 && gradient3(x, y * 1.4D, z, 720, 0x6C2FA747L) > 0.62D;
    }

    double caveMouthWeight(int x, int z) {
        return smoothstep(0.60, 0.77, gradient2(x, z, 673, 0x24E775BDL));
    }

    public TerrainLandform landform() {
        return landform;
    }

    public TerrainLandform.Type landformType(int x, int z) {
        return landform.typeAtSurface(x, z, surfaceHeight(x, z));
    }

    private double fbm3(double x, double y, double z, int period, int octaves, long salt) {
        double total = 0.0D;
        double amplitude = 1.0D;
        double normal = 0.0D;
        int currentPeriod = period;
        for (int i = 0; i < octaves; i++) {
            total += gradient3(x, y, z, currentPeriod, salt + i * 0x9E3779B9L) * amplitude;
            normal += amplitude;
            amplitude *= 0.5D;
            currentPeriod *= 2;
        }
        return total / normal * 0.5D + 0.5D;
    }

    private double ridged3(double x, double y, double z, int period, int octaves, long salt) {
        double total = 0.0D;
        double amplitude = 1.0D;
        double normal = 0.0D;
        int currentPeriod = period;
        for (int i = 0; i < octaves; i++) {
            double n = gradient3(x, y, z, currentPeriod, salt + i * 0x7F4A7C15L);
            double ridge = 1.0D - Math.abs(n);
            total += ridge * ridge * amplitude;
            normal += amplitude;
            amplitude *= 0.5D;
            currentPeriod *= 2;
        }
        return normal == 0.0D ? 0.0D : total / normal;
    }

    private double gradient2(int x, int z, int period, long salt) {
        return gradient2((double) x, (double) z, period, salt);
    }

    private double gradient2(double x, double z, int period, long salt) {
        double scale = period / (double) side;
        double u = x * scale;
        double v = z * scale;
        int x0 = (int) Math.floor(u);
        int z0 = (int) Math.floor(v);
        double tx = fade(u - x0);
        double tz = fade(v - z0);
        double a = dot2(x0, z0, u - x0, v - z0, period, salt);
        double b = dot2(x0 + 1, z0, u - x0 - 1.0D, v - z0, period, salt);
        double c = dot2(x0, z0 + 1, u - x0, v - z0 - 1.0D, period, salt);
        double d = dot2(x0 + 1, z0 + 1, u - x0 - 1.0D, v - z0 - 1.0D, period, salt);
        return lerp(lerp(a, b, tx), lerp(c, d, tx), tz);
    }

    private double gradient3(double x, double y, double z, int period, long salt) {
        double scale = period / (double) side;
        double u = x * scale;
        double v = z * scale;
        double w = y * scale;
        int x0 = (int) Math.floor(u);
        int z0 = (int) Math.floor(v);
        int y0 = (int) Math.floor(w);
        double tx = fade(u - x0);
        double tz = fade(v - z0);
        double ty = fade(w - y0);

        double a = dot3(x0, y0, z0, u - x0, w - y0, v - z0, period, salt);
        double b = dot3(x0 + 1, y0, z0, u - x0 - 1.0D, w - y0, v - z0, period, salt);
        double c = dot3(x0, y0, z0 + 1, u - x0, w - y0, v - z0 - 1.0D, period, salt);
        double d = dot3(x0 + 1, y0, z0 + 1, u - x0 - 1.0D, w - y0, v - z0 - 1.0D, period, salt);
        double e = dot3(x0, y0 + 1, z0, u - x0, w - y0 - 1.0D, v - z0, period, salt);
        double f = dot3(x0 + 1, y0 + 1, z0, u - x0 - 1.0D, w - y0 - 1.0D, v - z0, period, salt);
        double g = dot3(x0, y0 + 1, z0 + 1, u - x0, w - y0 - 1.0D, v - z0 - 1.0D, period, salt);
        double h = dot3(x0 + 1, y0 + 1, z0 + 1, u - x0 - 1.0D, w - y0 - 1.0D, v - z0 - 1.0D,
                period, salt);

        double lower = lerp(lerp(a, b, tx), lerp(c, d, tx), tz);
        double upper = lerp(lerp(e, f, tx), lerp(g, h, tx), tz);
        return lerp(lower, upper, ty) * 1.45D;
    }

    private double dot2(int x, int z, double dx, double dz, int period, long salt) {
        long hash = hash(x, 0, z, period, salt);
        int[] gradient = GRADIENTS_2[(int) (hash & 7L)];
        return gradient[0] * dx + gradient[1] * dz;
    }

    private double dot3(int x, int y, int z, double dx, double dy, double dz,
                        int period, long salt) {
        long hash = hash(x, y, z, period, salt);
        int[] gradient = GRADIENTS_3[(int) ((hash >>> 32) % GRADIENTS_3.length)];
        return gradient[0] * dx + gradient[1] * dy + gradient[2] * dz;
    }

    private long hash(int x, int y, int z, int period, long salt) {
        long hash = seed ^ salt;
        hash ^= (long) Math.floorMod(x, period) * 0x9E3779B97F4A7C15L;
        hash ^= (long) Math.floorMod(z, period) * 0xC2B2AE3D27D4EB4FL;
        hash ^= (long) (y + 4_096) * 0x165667B19E3779F9L;
        hash = (hash ^ (hash >>> 30)) * 0xBF58476D1CE4E5B9L;
        hash = (hash ^ (hash >>> 27)) * 0x94D049BB133111EBL;
        hash ^= hash >>> 31;
        return hash;
    }

    private static double fade(double t) {
        return t * t * t * (t * (t * 6.0D - 15.0D) + 10.0D);
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }
}
