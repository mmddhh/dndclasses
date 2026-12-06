package mdh.dndclasses.worldgen.terrain;

/**
 * Independent, seed-driven continental terrain used by the Dragon Terrain preset.
 *
 * <p>Large-scale relief follows irregular moving plates: only convergent boundary sections build
 * mountain belts. Continental mass, boundary warping, and small-scale ruggedness are separate
 * fields, so surface detail does not redraw the underlying landforms.</p>
 */
final class DragonTerrain {
    private static final int PLATE_CELLS = 8;
    private static final int PLATE_SIZE = WorldTopology.DEFAULT_SIDE / PLATE_CELLS;
    private final WorldTopology topology;
    private final long seed;

    DragonTerrain(WorldTopology topology, long seed) {
        this.topology = topology;
        this.seed = seed;
    }

    double height(int x, int z) {
        int wx = topology.wrap(x), wz = topology.wrap(z);
        double macro = 0.62 * noise(wx, wz, 15680, 0x647261676f6eL)
                + 0.27 * noise(wx, wz, 7840, 0x636f6e74696eL)
                + 0.11 * noise(wx, wz, 3920, 0x7368656c66L);
        double islands = noise(wx, wz, 1960, 0x69736c616e64L);
        double continentalness = Math.max(-1, Math.min(1, macro + 0.10 * islands));
        double land = smooth(-0.20, 0.19, continentalness);
        double base;
        if (land <= 0) {
            double deep = smooth(-0.92, -0.20, continentalness);
            base = TerrainModel.SEA_LEVEL - 30 - 145 * deep;
        } else {
            double interior = smooth(0.0, 1.0, land);
            base = TerrainModel.SEA_LEVEL - 14 + 105 * interior;
            base += 12 * noise(wx, wz, 1960, 0x75706c616e64L) * interior;
        }

        Boundary boundary = boundary(wx, wz);
        double distance = Math.min(1, boundary.distance / 1750.0);
        double belt = 1 - smooth(0.05, 1, distance);
        double convergence = smooth(0.08, 0.65, boundary.convergence);
        double collision = belt * convergence * land;

        // Broad collision shoulders merge into a noisy, branching alpine core.
        double mountainField = 0.52
                + 0.23 * noise(wx, wz, 3920, 0x6d6f756e7461L)
                + 0.15 * noise(wx, wz, 1960, 0x696e72696467L)
                + 0.10 * noise(wx, wz, 980, 0x73756272696467L);
        double summitTexture = Math.max(0, noise(wx, wz, 980, 0x616c70696e65L));
        double relief = collision * (48 + 125 * Math.max(0.12, mountainField)
                + 40 * summitTexture);

        // Cratons lift far inland and subside toward the coast, while allowing broad basins.
        double craton = Math.max(0, noise(wx, wz, 7840, 0x637261746f6eL));
        double upland = land * Math.max(0, continentalness) * 24 * craton;
        double roughness = land * (6 * noise(wx, wz, 1960, 0x65726f73696f6eL)
                + 1.5 * noise(wx, wz, 980, 0x73757266616365L));
        return Math.max(TerrainColumns.MIN_Y + 8,
                Math.min(390, base + relief + upland + roughness));
    }

    private Boundary boundary(int x, int z) {
        // Modest domain warping makes plate edges wander without repeating geometric rings.
        int wx = topology.wrap((int) Math.round(x + 720 * noise(x, z, 1960, 0x7761727078L)));
        int wz = topology.wrap((int) Math.round(z + 720 * noise(x + 391, z - 617, 1960, 0x776172707aL)));
        int gx = Math.floorDiv(wx, PLATE_SIZE), gz = Math.floorDiv(wz, PLATE_SIZE);
        double nearest = Double.POSITIVE_INFINITY, second = Double.POSITIVE_INFINITY;
        int ax = 0, az = 0, bx = 0, bz = 0;
        double acx = 0, acz = 0, bcx = 0, bcz = 0;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                int cx = Math.floorMod(gx + dx, PLATE_CELLS);
                int cz = Math.floorMod(gz + dz, PLATE_CELLS);
                long id = ((long) cz << 32) | (cx & 0xffffffffL);
                double jitterX = (unit(id, 0x706c61746578L) - 0.5) * 0.78 * PLATE_SIZE;
                double jitterZ = (unit(id, 0x706c6174657aL) - 0.5) * 0.78 * PLATE_SIZE;
                double centerX = topology.wrap((int) Math.round(cx * PLATE_SIZE + PLATE_SIZE * 0.5 + jitterX));
                double centerZ = topology.wrap((int) Math.round(cz * PLATE_SIZE + PLATE_SIZE * 0.5 + jitterZ));
                double dxWorld = topology.delta(wx, (int) centerX);
                double dzWorld = topology.delta(wz, (int) centerZ);
                double squared = dxWorld * dxWorld + dzWorld * dzWorld;
                if (squared < nearest) {
                    second = nearest; bx = ax; bz = az; bcx = acx; bcz = acz;
                    nearest = squared; ax = cx; az = cz; acx = centerX; acz = centerZ;
                } else if (squared < second) {
                    second = squared; bx = cx; bz = cz; bcx = centerX; bcz = centerZ;
                }
            }
        }
        double firstDistance = Math.sqrt(nearest), secondDistance = Math.sqrt(second);
        double nx = topology.delta((int) acx, (int) bcx);
        double nz = topology.delta((int) acz, (int) bcz);
        double length = Math.max(1, Math.hypot(nx, nz));
        nx /= length; nz /= length;
        double[] motionA = motion(ax, az), motionB = motion(bx, bz);
        double convergence = (motionA[0] - motionB[0]) * nx + (motionA[1] - motionB[1]) * nz;
        // Distance between the two nearest nuclei approximates distance to their boundary.
        return new Boundary(Math.max(0, (secondDistance - firstDistance) * 0.5), convergence);
    }

    private double[] motion(int x, int z) {
        long id = ((long) z << 32) | (x & 0xffffffffL);
        double vx = unit(id, 0x6d6f74696f6e78L) * 2 - 1;
        double vz = unit(id, 0x6d6f74696f6e7aL) * 2 - 1;
        double magnitude = Math.max(0.01, Math.hypot(vx, vz));
        double speed = 0.45 + 0.55 * unit(id, 0x7370656564L);
        return new double[]{vx / magnitude * speed, vz / magnitude * speed};
    }

    private double noise(double x, double z, int spacing, long salt) {
        double sx = x / (double) spacing, sz = z / (double) spacing;
        int ix = (int) Math.floor(sx), iz = (int) Math.floor(sz);
        double tx = fade(sx - ix), tz = fade(sz - iz);
        int period = topology.sideBlocks() / spacing;
        double a = gradient(ix, iz, sx - ix, sz - iz, period, salt);
        double b = gradient(ix + 1, iz, sx - ix - 1, sz - iz, period, salt);
        double c = gradient(ix, iz + 1, sx - ix, sz - iz - 1, period, salt);
        double d = gradient(ix + 1, iz + 1, sx - ix - 1, sz - iz - 1, period, salt);
        return Math.max(-1, Math.min(1,
                mix(mix(a, b, tx), mix(c, d, tx), tz) * 1.6));
    }

    private double gradient(int x, int z, double dx, double dz, int period, long salt) {
        long lattice = ((long) Math.floorMod(z, period) << 32) | (Math.floorMod(x, period) & 0xffffffffL);
        int direction = (int) (hash(lattice ^ seed ^ salt) & 7);
        double gx = switch (direction) {
            case 0, 4, 5 -> 1; case 1, 6, 7 -> -1; default -> 0;
        };
        double gz = switch (direction) {
            case 2, 4, 6 -> 1; case 3, 5, 7 -> -1; default -> 0;
        };
        return (gx * dx + gz * dz) * 0.7071067811865476;
    }

    private double unit(long value, long salt) {
        return (hash(value ^ seed ^ salt) >>> 11) * 0x1.0p-53;
    }

    private static long hash(long value) {
        value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
        value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL;
        return value ^ (value >>> 31);
    }

    private static double fade(double t) { return t * t * t * (t * (t * 6 - 15) + 10); }
    private static double mix(double a, double b, double t) { return a + (b - a) * t; }
    private static double smooth(double a, double b, double v) {
        double t = Math.max(0, Math.min(1, (v - a) / (b - a)));
        return t * t * (3 - 2 * t);
    }

    private record Boundary(double distance, double convergence) {}
}
