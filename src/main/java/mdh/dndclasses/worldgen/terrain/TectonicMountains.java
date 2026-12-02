package mdh.dndclasses.worldgen.terrain;

/** Mountains follow the white contour in the atlas. Distance inward supplies the ridge relief. */
final class TectonicMountains {
    static final int HILL_START = 100;
    static final int PLATEAU_START = 150;
    static final int MOUNTAIN_START = 160;
    static final int WHITE = MOUNTAIN_START - TectonicSnapshot.SEA;
    static final double MAX_RELIEF = 300 - MOUNTAIN_START;
    static final double FACE = Math.tan(Math.toRadians(50));
    private final int side;
    private final short[] distance, support;
    private final long seed;
    private final TectonicRidgeLines ridges;

    TectonicMountains(TectonicSnapshot map, long seed) {
        this.seed = seed;
        side = map.gridSide();
        distance = new short[side * side];
        for (int i = 0; i < distance.length; i++) {
            if (!map.oceanCell(i) && !map.lakeCell(i) && map.elevation(i) > WHITE) distance[i] = 30000;
        }
        // Periodic chamfer distance: axial and diagonal steps cost 10 and 14.
        for (int repeat = 0; repeat < 2; repeat++) {
            sweep(distance, 1, false);
            sweep(distance, -1, false);
        }
        support = distance.clone();
        for (int repeat = 0; repeat < 2; repeat++) {
            sweep(support, 1, true);
            sweep(support, -1, true);
        }
        ridges = new TectonicRidgeLines(distance, side);
    }

    private void sweep(short[] field, int step, boolean spread) {
        int start = step > 0 ? 0 : side - 1;
        for (int z = start; z >= 0 && z < side; z += step) {
            int row = z * side, up = Math.floorMod(z - step, side) * side;
            for (int x = start; x >= 0 && x < side; x += step) {
                int left = x == start ? side - 1 - start : x - step;
                int right = x == side - 1 - start ? start : x + step;
                int i = row + x;
                if (distance[i] == 0) continue;
                if (spread) {
                    field[i] = (short) Math.max(field[i], Math.max(Math.max(field[row + left], field[up + x]) - 4,
                            Math.max(field[up + left], field[up + right]) - 6));
                } else {
                    field[i] = (short) Math.min(field[i], Math.min(Math.min(field[row + left], field[up + x]) + 10,
                            Math.min(field[up + left], field[up + right]) + 14));
                }
            }
        }
    }

    record Slope(double height, double textureWeight) {}

    Slope mountainSlope(int x, int z, double original, TectonicSnapshot map) {
        double base = Math.min(original, WHITE + TectonicSnapshot.SEA);
        double mask = Math.max(0, original - WHITE - TectonicSnapshot.SEA);
        if (mask == 0) return new Slope(base, 0);
        double d = field(distance, x, z) / 10, width = field(support, x, z) / 10;
        double inward = Math.max(0, d - 0.5) * 32;
        if (mask < 2.0) {
            double gx = (map.continuousGround(x + 4, z) - map.continuousGround(x - 4, z)) / 8;
            double gz = (map.continuousGround(x, z + 4) - map.continuousGround(x, z - 4)) / 8;
            double contourRun = mask / Math.max(0.015, Math.hypot(gx, gz));
            inward = mix(contourRun, inward, fade(mask / 2));
        }
        double halfWidth = Math.max(0, width - 0.5) * 32;
        double crestHeight = MAX_RELIEF * Math.tanh(FACE * halfWidth / MAX_RELIEF);
        double apron = FACE * inward;
        double waist = halfWidth > 0 ? inward / halfWidth : 0;
        var ridge = ridges.profile(x, z);
        double flank = Math.max(0, waist) * crestHeight * 0.40;
        double awayFromCrest = fade(Math.min(1, Math.max(0, (ridge.distance() - 4) / 22)));
        // Ease the joins on the flanks; keep the crest and the outer height limit intact.
        double join = 6 * awayFromCrest * Math.min(1, apron / 24);
        double face = smoothMax(flank, ridge.relief(), join);
        double relief = Math.max(0, -smoothMax(-apron, -face, join));
        return new Slope(base + relief, awayFromCrest * Math.min(1, relief / 20));
    }

    private static double smoothMax(double a, double b, double radius) {
        double value = Math.max(a, b);
        if (radius <= 0) return value;
        double overlap = Math.max(0, radius - Math.abs(a - b));
        return value + overlap * overlap / (4 * radius);
    }

    double uplandElevation(int x, int z, double base) {
        if (base >= PLATEAU_START) {
            double intoPlateau = (base - PLATEAU_START) / 10;
            double blend = fade(1 - Math.abs(intoPlateau * 2 - 1));
            return shelf(base) + blend * 3 * noise(x, z, 560);
        }
        double blend = fade(Math.min(1, (base - HILL_START) / 12))
                * fade(Math.min(1, (PLATEAU_START - base) / 16));
        return shelf(base) + blend * 22 * noise(x, z, 280);
    }

    private static double shelf(double base) {
        double foot = PLATEAU_START - 20;
        if (base <= foot) return base;
        if (base >= PLATEAU_START) {
            double t = (base - PLATEAU_START) / (MOUNTAIN_START - PLATEAU_START);
            return PLATEAU_START + 3 + t * (1.5 + 5.5 * t);
        }
        double t = (base - foot) / (PLATEAU_START - foot);
        // The upper hillside meets the plateau with the same shallow slope.
        return base + t * t * (26 - 23 * t);
    }

    double rockTexture(int x, int z, Slope slope, TectonicSnapshot map) {
        if (slope.textureWeight == 0) return 0;
        double gx = (slopeHeight(x + 8, z, map) - slope.height) / 8;
        double gz = (slopeHeight(x, z + 8, map) - slope.height) / 8;
        double steep = Math.hypot(gx, gz);
        if (steep < 0.04) return 0;
        // Average one noise field along the fall line of the already shaped face.
        // The world coordinates stay fixed, so changing slope cannot rotate a separate lattice into view.
        double reach = 22 / (steep + 0.18);
        double dx = gx * reach, dz = gz * reach;
        double along = noise(x - dx, z - dz, 56) + noise(x + dx, z + dz, 56);
        return (2.2 * noise(x, z, 56) + 1.1 * along) * slope.textureWeight
                * fade(Math.min(1, steep / 0.35)) / (1 + steep * 0.5);
    }

    private double slopeHeight(int x, int z, TectonicSnapshot map) {
        x = Math.floorMod(x, WorldTopology.DEFAULT_SIDE);
        z = Math.floorMod(z, WorldTopology.DEFAULT_SIDE);
        double original = map.continuousGround(x, z);
        return original > MOUNTAIN_START ? mountainSlope(x, z, original, map).height
                : original >= HILL_START ? uplandElevation(x, z, original) : original;
    }

    private double field(short[] f, int x, int z) {
        int wx = Math.floorMod(x - 16, WorldTopology.DEFAULT_SIDE);
        int wz = Math.floorMod(z - 16, WorldTopology.DEFAULT_SIDE);
        int col = wx >> 5, row = wz >> 5, next = (col + 1) % side, south = ((row + 1) % side) * side;
        row *= side;
        double u = (wx & 31) / 32.0, v = (wz & 31) / 32.0;
        return mix(mix(f[row + col], f[row + next], u), mix(f[south + col], f[south + next], u), v);
    }

    // Gradient Perlin on a Cartesian lattice; the world period is an integer number of cells.
    private double noise(double x, double z, int spacing) {
        int period = WorldTopology.DEFAULT_SIDE / spacing;
        double sx = x / spacing, sz = z / spacing;
        int ix = (int) Math.floor(sx), iz = (int) Math.floor(sz);
        int a = Math.floorMod(ix, period), b = Math.floorMod(iz, period);
        double u = sx - ix, v = sz - iz;
        int east = (a + 1) % period, south = (b + 1) % period;
        return mix(mix(dot(a, b, u, v), dot(east, b, u - 1, v), fade(u)),
                mix(dot(a, south, u, v - 1), dot(east, south, u - 1, v - 1), fade(u)), fade(v));
    }

    private double dot(int x, int z, double u, double v) {
        long h = seed ^ x * 0x9e3779b97f4a7c15L ^ z * 0xbf58476d1ce4e5b9L;
        h = (h ^ (h >>> 30)) * 0xbf58476d1ce4e5b9L;
        return switch ((int) (h ^ (h >>> 27)) & 7) {
            case 0 -> u; case 1 -> -u; case 2 -> v; case 3 -> -v;
            case 4 -> (u + v) * 0.7071; case 5 -> (u - v) * 0.7071;
            case 6 -> (v - u) * 0.7071; default -> -(u + v) * 0.7071;
        };
    }

    private static double fade(double t) { return t * t * t * (t * (6 * t - 15) + 10); }
    private static double mix(double a, double b, double t) { return a + (b - a) * t; }
}
