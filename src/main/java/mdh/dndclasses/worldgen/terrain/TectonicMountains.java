package mdh.dndclasses.worldgen.terrain;

import java.util.List;

/** Mountains follow the white contour in the atlas. Distance inward supplies the ridge relief. */
final class TectonicMountains {
    static final int HILL_START = 100;
    static final int PLATEAU_START = 150;
    static final int MOUNTAIN_START = 160;
    static final int WHITE = MOUNTAIN_START - TectonicSnapshot.SEA;
    static final double MAX_RELIEF = 300 - MOUNTAIN_START;
    static final double FACE = Math.tan(Math.toRadians(50));
    private final int side;
    private final short[] distance;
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
            sweep(distance, 1);
            sweep(distance, -1);
        }
        ridges = new TectonicRidgeLines(distance, side, map, seed);
    }

    List<TectonicRidgeLines.PeakPair> peakPairs() { return ridges.peakPairs(); }

    private void sweep(short[] field, int step) {
        int start = step > 0 ? 0 : side - 1;
        for (int z = start; z >= 0 && z < side; z += step) {
            int row = z * side, up = Math.floorMod(z - step, side) * side;
            for (int x = start; x >= 0 && x < side; x += step) {
                int left = x == start ? side - 1 - start : x - step;
                int right = x == side - 1 - start ? start : x + step;
                int i = row + x;
                if (distance[i] == 0) continue;
                field[i] = (short) Math.min(field[i], Math.min(Math.min(field[row + left], field[up + x]) + 10,
                        Math.min(field[up + left], field[up + right]) + 14));
            }
        }
    }

    record Slope(double height, double textureWeight) {}

    Slope mountainSlope(int x, int z, double original, TectonicSnapshot map) {
        return mountainSlope(x, z, original, map, false);
    }

    Slope mountainSlope(int x, int z, double original, TectonicSnapshot map, boolean legacy) {
        double base = Math.min(original, WHITE + TectonicSnapshot.SEA);
        double mask = Math.max(0, original - WHITE - TectonicSnapshot.SEA);
        if (mask == 0) return new Slope(base, 0);
        double d = field(distance, x, z) / 10;
        double inward = Math.max(0, d - 0.5) * 32;
        if (mask < 2.0) {
            double gx = (map.continuousGround(x + 4, z) - map.continuousGround(x - 4, z)) / 8;
            double gz = (map.continuousGround(x, z + 4) - map.continuousGround(x, z - 4)) / 8;
            double contourRun = mask / Math.max(0.015, Math.hypot(gx, gz));
            inward = mix(Math.min(inward + 16, contourRun), inward, fade(mask / 2));
        }
        var ridge = ridges.profile(x, z, legacy);
        double awayFromCrest = fade(Math.min(1, Math.max(0, (ridge.distance() - 4) / 22)));
        double relief = ridge.relief() * fade(Math.min(1, inward / (20 + 0.5 * ridge.relief())))
                * fade(Math.min(1, mask / 1.5));
        return new Slope(base + relief, awayFromCrest * Math.min(1, relief / 20));
    }

    double uplandElevation(int x, int z, double base) {
        if (base >= PLATEAU_START) {
            double intoPlateau = (base - PLATEAU_START) / 10;
            double blend = fade(1 - Math.abs(intoPlateau * 2 - 1));
            return shelf(base) + blend * 3 * noise(x, z, 560);
        }
        double blend = fade(Math.min(1, (base - HILL_START) / 12))
                * fade(Math.min(1, (PLATEAU_START - base) / 16));
        double shoulder = noise(x, z, 280);
        return shelf(base + blend * 12 * shoulder) + blend * 13 * noise(x + 157, z - 79, 560);
    }

    double rangeHeight(double crest, double original) {
        // Broad uplift carries the shoulders; the sharp crest uses the remaining height budget.
        double uplift = Math.min(1, Math.max(0, (original - MOUNTAIN_START) / 95));
        double shoulder = 27 * fade(uplift);
        double ridge = Math.max(0, crest - MOUNTAIN_START);
        return MOUNTAIN_START + shoulder + ridge * (1 - shoulder / MAX_RELIEF);
    }

    double foothill(int x, int z, double original) {
        if (original <= HILL_START) return 0;
        var ridge = ridges.profile(x, z);
        double apron = 1 - fade(clamp((ridge.distance() - 55) / 130));
        return 17 * apron * fade(clamp((original - HILL_START) / 48))
                * (1 - fade(clamp((original - MOUNTAIN_START) / 38)));
    }

    double slopeAdjustment(int x, int z, double original, TectonicSnapshot map) {
        if (original < 85) return 0;
        double gx = map.continuousGround(x + 12, z) - map.continuousGround(x - 12, z);
        double gz = map.continuousGround(x, z + 12) - map.continuousGround(x, z - 12);
        double run = Math.hypot(gx, gz);
        if (run < 0.42) return 0;
        // Displace existing contours along the fall line. Stretch the field along
        // that line so ribs and hollows run downhill instead of forming round bumps.
        double gxUnit = gx / run, gzUnit = gz / run;
        double cross = noise(x * 2.25 + 517, z + 193, 112);
        double across = noise(x - 139, z * 2.25 - 317, 112);
        double shift = 40 * mix(cross, across, gxUnit * gxUnit) * fade(clamp((run - 0.42) / 2.7));
        double px = x + gxUnit * shift, pz = z + gzUnit * shift;
        int ix = (int) Math.floor(px), iz = (int) Math.floor(pz);
        double u = px - ix, v = pz - iz;
        double displaced = mix(mix(map.continuousGround(ix, iz), map.continuousGround(ix + 1, iz), u),
                mix(map.continuousGround(ix, iz + 1), map.continuousGround(ix + 1, iz + 1), u), v);
        return Math.max(-9, Math.min(9, displaced - original)) * fade(clamp((original - 85) / 15));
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

    record SnowCover(int layers, boolean ice) {}

    SnowCover snowCover(int x, int z, double temperature, boolean alpine, TectonicSnapshot map) {
        return snowCover(x, z, temperature, alpine, map, false);
    }

    SnowCover snowCover(int x, int z, double temperature, boolean alpine, TectonicSnapshot map, boolean legacy) {
        // Climate controls the snowline. Each covered block gets its own depth, like loose snowfall.
        double amount = clamp((0.75 - temperature + 2.4 * noise(x + 391, z - 223, 280)) / 6);
        if (!alpine || amount <= 0) return new SnowCover(snowLayers(x, z, amount, legacy), false);
        double center = slopeHeight(x, z, map);
        double west = slopeHeight(x - 12, z, map), east = slopeHeight(x + 12, z, map);
        double north = slopeHeight(x, z - 12, map), south = slopeHeight(x, z + 12, map);
        double steep = Math.hypot(east - west, south - north) / 24;
        double hollow = (west + east + north + south) / 4 - center;
        double retention = 1 - 0.66 * fade(clamp((steep - 0.45) / 1.15));
        retention *= 1 - fade(clamp((steep - 1.65) / 0.75));
        int layers = snowLayers(x, z, amount * retention, legacy);
        // A flat cross-section trough can hold ice. A single negative texture value cannot.
        boolean ice = temperature <= -8 && steep < 0.30 && hollow > 1.6
                && Math.max(Math.min(west, east), Math.min(north, south)) > center + 2;
        return new SnowCover(layers, ice);
    }

    private int snowLayers(int x, int z, double coverage, boolean legacy) {
        if (legacy) return (int) Math.round(8 * coverage);
        if (coverage < 0.0625) return 0;
        return 4 + (int) Long.remainderUnsigned(snowHash(x, z, 0x218baL), 3);
    }

    private long snowHash(int x, int z, long salt) {
        long h = seed ^ salt ^ x * 0x9e3779b97f4a7c15L ^ z * 0xbf58476d1ce4e5b9L;
        h = (h ^ (h >>> 30)) * 0xbf58476d1ce4e5b9L;
        return h ^ (h >>> 27);
    }

    private static double clamp(double value) { return Math.max(0, Math.min(1, value)); }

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
