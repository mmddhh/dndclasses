package mdh.dndclasses.worldgen.terrain;

/** Mountains follow the white contour in the atlas. Distance inward supplies the ridge relief. */
final class TectonicMountains {
    static final int WHITE = 110;
    private final int side;
    private final short[] distance, support;
    private final long seed;

    TectonicMountains(TectonicSnapshot map, long seed) {
        this.seed = seed;
        side = map.gridSide();
        distance = new short[side * side];
        for (int i = 0; i < distance.length; i++) {
            if (!map.oceanCell(i) && !map.lakeCell(i) && map.elevation(i) >= WHITE) distance[i] = 30000;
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

    int elevation(int x, int z, double original) {
        double base = Math.min(original, WHITE + TectonicSnapshot.SEA);
        double mask = Math.max(0, original - WHITE - TectonicSnapshot.SEA);
        if (mask == 0) return (int) Math.round(base);
        double d = field(distance, x, z) / 10, width = field(support, x, z) / 10;
        double n = noise(x, z, 56), detail = noise(x, z, 14);
        double inward = Math.max(0, d - 0.5 + n * 0.32);
        double crest = Math.min(1, inward / Math.max(0.5, width - 0.5));
        double fade = Math.min(1, mask / 5);
        // 130 degrees on the inside of the foot means a 50 degree face.
        // Limit height on broad belts without clipping the crest into a flat top.
        double run = inward * 32;
        double face = Math.tan(Math.toRadians(50)) * run;
        double relief = (124 * face / (124 + face)) * Math.pow(crest, 1.35 + n * 0.24);
        return (int) Math.round(base + fade * Math.max(0, relief + 8 * n + 3 * detail));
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
    private double noise(int x, int z, int spacing) {
        int a = x / spacing, b = z / spacing, period = WorldTopology.DEFAULT_SIDE / spacing;
        double u = (x % spacing) / (double) spacing, v = (z % spacing) / (double) spacing;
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
