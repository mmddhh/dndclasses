package mdh.dndclasses.worldgen.terrain;

import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** Seeded block-scale landforms. Each feature ends inside its owning region. */
final class TectonicDetails {
    private static final int REGION = 256;
    private static final int SIDE = WorldTopology.DEFAULT_SIDE / REGION;
    private static final int[] AX = {1, 2, 1, 1, 0, 1, 1, 2};
    private static final int[] AZ = {0, 1, 1, 2, 1, -2, -1, -1};
    private final AtomicReferenceArray<Features> regions = new AtomicReferenceArray<>(SIDE * SIDE);
    private final TectonicSnapshot map;
    private final TerrainModel climate;
    private final long seed;

    record Features(Ridge ridge, Pond pond, Rift rift) {}

    record Ridge(int x, int z, double dx, double dz, double halfLength, double halfWidth,
                 double height, double bend) {
        double rise(int px, int pz) {
            double along = (px - x) * dx + (pz - z) * dz;
            double end = Math.abs(along) / halfLength;
            if (end >= 1) return 0;
            double taper = Math.min(1, (1 - end) / 0.40);
            double across = (pz - z) * dx - (px - x) * dz - bend * (1 - end * end);
            // Linear cross-section. At the ends both its width and height approach zero.
            return height * Math.max(0, taper - Math.abs(across) / halfWidth);
        }
    }

    record Pond(int x, int z, int radius, int water) {
        int depth(int px, int pz) {
            double distance = distance(px, pz);
            return distance >= 1 ? 0 : 1 + (int) Math.round(3 * (1 - distance));
        }

        double distance(int px, int pz) {
            return pondDistance(px - x, pz - z, radius);
        }
    }

    record Rift(int x, int z, boolean alongX, int length) {
        int incision(int px, int pz) {
            int along = alongX ? px - x : pz - z;
            int across = alongX ? pz - z : px - x;
            if (Math.abs(along) >= length || Math.abs(across) >= 14) return 0;
            double t = along / (double) length;
            double u = Math.abs(across - 6 * t * (1 - t * t));
            return (int) (24 * Math.max(0, Math.min(1, (1 - Math.abs(t)) * 3) - u / 10));
        }
    }

    TectonicDetails(TectonicSnapshot map, TerrainModel climate, long seed) {
        this.map = map;
        this.climate = climate;
        this.seed = seed;
    }

    Features at(int x, int z) {
        int rx = x / REGION, rz = z / REGION;
        int index = rz * SIDE + rx;
        Features cached = regions.get(index);
        if (cached != null) return cached;
        Features created = create(rx * REGION, rz * REGION);
        return regions.compareAndSet(index, null, created) ? created : regions.get(index);
    }

    private Features create(int x0, int z0) {
        var random = new SplittableRandom(seed ^ x0 * 0x9E3779B97F4A7C15L ^ z0 * 0xD1B54A32D192ED03L);
        int x = x0 + 128 + random.nextInt(-12, 13), z = z0 + 128 + random.nextInt(-12, 13);
        int ground = map.naturalGround(x, z);
        Ridge ridge = null;
        Rift rift = null;
        Pond pond = null;
        if (ground >= 108) {
            // Prefer the axis along which high terrain already continues on both sides.
            int best = Integer.MIN_VALUE, ax = 1, az = 0;
            for (int d = 0; d < AX.length; d++) {
                int dx = AX[d], dz = AZ[d];
                double scale = 64 / Math.sqrt(dx * dx + dz * dz);
                int ox = (int) Math.round(dx * scale), oz = (int) Math.round(dz * scale);
                int positive = map.naturalGround(x + ox, z + oz);
                int negative = map.naturalGround(x - ox, z - oz);
                int score = Math.min(positive, negative) * 2 - Math.abs(positive - negative);
                if (score > best) { best = score; ax = dx; az = dz; }
            }
            if (best >= 175) {
                double norm = 1 / Math.sqrt(ax * ax + az * az);
                double length = random.nextDouble(67, 91), width = random.nextDouble(16, 32);
                double height = random.nextInt(11) == 0 ? Math.max(24, random.nextInt(286, 303) - ground)
                        : random.nextDouble(17, 43);
                // Omit ridges whose footprint crosses a water corridor.
                boolean dry = true;
                for (int along = -80; along <= 80 && dry; along += 16) {
                    for (int across = -32; across <= 32 && dry; across += 16) {
                        var p = map.sample(x + (int) (norm * (ax * along - az * across)),
                                z + (int) (norm * (az * along + ax * across)));
                        dry = p.water() < p.ground() && !p.bank();
                    }
                }
                if (dry) ridge = new Ridge(x, z, ax * norm, az * norm, length, width, height, random.nextDouble(-10, 10));
            }
        }
        if (ridge == null && ground >= 84 && random.nextInt(13) == 0) {
            rift = new Rift(x, z, random.nextBoolean(), random.nextInt(40, 80));
        }
        if (ground >= 65 && ground <= 95 && random.nextInt(4) == 0
                && climate.tectonicHumidity(x, z, ground, map) >= 0.64) {
            int radius = random.nextInt(5, 12), rim = Integer.MAX_VALUE;
            boolean clear = true;
            for (int dz = -radius - 3; dz <= radius + 3 && clear; dz++) {
                for (int dx = -radius - 3; dx <= radius + 3; dx++) {
                    var p = map.sample(x + dx, z + dz);
                    if (p.water() >= p.ground() || p.bank()) { clear = false; break; }
                    double distance = pondDistance(dx, dz, radius);
                    if (distance >= 1 && distance < 1.4) rim = Math.min(rim, p.ground());
                }
            }
            if (clear && Math.abs(ground - rim) <= 4) {
                pond = new Pond(x, z, radius, rim - 1);
                rift = null;
            }
        }
        return new Features(ridge, pond, rift);
    }

    private static double pondDistance(int dx, int dz, int radius) {
        double u = dx + 0.28 * dz;
        return (u * u + dz * dz * 1.32) / (radius * radius);
    }
}
