package mdh.dndclasses.worldgen.terrain;

import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** Seeded block-scale landforms. Each feature ends inside its owning region. */
final class TectonicDetails {
    private static final int REGION = 896;
    private static final int SIDE = WorldTopology.DEFAULT_SIDE / REGION;
    private static final int[] AX = {1, 2, 1, 1, 0, 1, 1, 2};
    private static final int[] AZ = {0, 1, 1, 2, 1, -2, -1, -1};
    private static final int LOCAL = 256;
    private static final int LOCAL_SIDE = WorldTopology.DEFAULT_SIDE / LOCAL;
    private final AtomicReferenceArray<Features> regions = new AtomicReferenceArray<>(LOCAL_SIDE * LOCAL_SIDE);
    private final AtomicReferenceArray<Ridge> mountains = new AtomicReferenceArray<>(SIDE * SIDE);
    private static final Ridge NO_RIDGE = new Ridge(0, 0, 1, 0, 1, 1, 0, 0, 0, 0, 0);
    private final TectonicSnapshot map;
    private final TerrainModel climate;
    private final long seed;

    record Features(Pond pond, Rift rift) {}

    record Ridge(int x, int z, double dx, double dz, double halfLength, double halfWidth,
                 double height, double bend, double startFoot, double endFoot, double centerFoot) {
        double rise(int px, int pz) {
            double along = (px - x) * dx + (pz - z) * dz;
            double end = Math.abs(along) / halfLength;
            if (end >= 1) return 0;
            double taper = Math.min(1, (1 - end) / 0.40);
            double across = (pz - z) * dx - (px - x) * dz - bend * (1 - end * end);
            // Linear cross-section. At the ends both its width and height approach zero.
            return height * Math.max(0, taper - Math.abs(across) / halfWidth);
        }

        double elevation(int px, int pz, double foothill) {
            double along = ((px - x) * dx + (pz - z) * dz) / halfLength;
            double across = (pz - z) * dx - (px - x) * dz - bend * (1 - along * along);
            double limit = Math.max(Math.abs(along), Math.abs(across) / (halfWidth * 1.5));
            if (limit >= 1) return foothill;
            double weight = Math.min(1, (1 - limit) * 4);
            weight = weight * weight * (3 - 2 * weight);
            double foot = centerFoot + Math.abs(along) * ((along < 0 ? startFoot : endFoot) - centerFoot);
            return foothill + (foot - foothill) * weight + rise(px, pz);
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
        int rx = x / LOCAL, rz = z / LOCAL;
        int index = rz * LOCAL_SIDE + rx;
        Features cached = regions.get(index);
        if (cached != null) return cached;
        Features created = create(rx * LOCAL, rz * LOCAL);
        return regions.compareAndSet(index, null, created) ? created : regions.get(index);
    }

    Ridge ridgeAt(int x, int z) {
        int rx = x / REGION, rz = z / REGION;
        int index = rz * SIDE + rx;
        Ridge ridge = mountains.get(index);
        if (ridge == null) {
            Ridge created = mountain(rx * REGION, rz * REGION, random(rx * REGION, rz * REGION));
            if (!mountains.compareAndSet(index, null, created == null ? NO_RIDGE : created)) {
                ridge = mountains.get(index);
            } else ridge = created;
        }
        return ridge == NO_RIDGE ? null : ridge;
    }

    static double foothill(int ground) {
        double relief = ground - 82;
        return relief <= 0 ? ground : 82 + relief * 24 / (24 + relief);
    }

    private Features create(int x0, int z0) {
        var random = random(x0, z0);
        int x = x0 + 128 + random.nextInt(-12, 13), z = z0 + 128 + random.nextInt(-12, 13);
        int ground = map.naturalGround(x, z);
        Rift rift = null;
        Pond pond = null;
        if (ground >= 84 && random.nextInt(13) == 0) {
            rift = new Rift(x, z, random.nextBoolean(), random.nextInt(40, 80));
        }
        if (ground >= 65 && ground <= 82 && random.nextInt(4) == 0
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
        return new Features(pond, rift);
    }

    private SplittableRandom random(int x, int z) {
        return new SplittableRandom(seed ^ x * 0x9E3779B97F4A7C15L ^ z * 0xD1B54A32D192ED03L);
    }

    private Ridge mountain(int x0, int z0, SplittableRandom random) {
        int x = x0 + 448, z = z0 + 448;
        int ground = 107;
        for (int dz = 224; dz <= 672; dz += 56) {
            for (int dx = 224; dx <= 672; dx += 56) {
                int g = map.naturalGround(x0 + dx, z0 + dz);
                if (g > ground) { ground = g; x = x0 + dx; z = z0 + dz; }
            }
        }
        if (ground >= 108) {
            int best = Integer.MIN_VALUE, ax = 1, az = 0;
            for (int d = 0; d < AX.length; d++) {
                int dx = AX[d], dz = AZ[d];
                double scale = 112 / Math.sqrt(dx * dx + dz * dz);
                int ox = (int) Math.round(dx * scale), oz = (int) Math.round(dz * scale);
                int positive = map.naturalGround(x + ox, z + oz);
                int negative = map.naturalGround(x - ox, z - oz);
                int score = Math.min(positive, negative) * 2 - Math.abs(positive - negative);
                if (score > best) { best = score; ax = dx; az = dz; }
            }
            if (best >= 175) {
                double norm = 1 / Math.sqrt(ax * ax + az * az);
                double dx = ax * norm, dz = az * norm;
                double length = random.nextDouble(135, 186), width = random.nextDouble(53, 76);
                double centerFoot = (foot(x, z, -dz, dx, width) + foot(x, z, dz, -dx, width)) / 2;
                double startFoot = foot(x, z, -dx, -dz, length), endFoot = foot(x, z, dx, dz, length);
                double peak = random.nextInt(11) == 0 ? random.nextInt(286, 303)
                        : Math.min(235, ground + random.nextInt(15, 45));
                return new Ridge(x, z, dx, dz, length, width, peak - centerFoot,
                        random.nextDouble(-18, 18), startFoot, endFoot, centerFoot);
            }
        }
        return null;
    }

    private double foot(int x, int z, double dx, double dz, double distance) {
        return foothill(map.naturalGround(x + (int) Math.round(dx * distance),
                z + (int) Math.round(dz * distance)));
    }

    private static double pondDistance(int dx, int dz, int radius) {
        double u = dx + 0.28 * dz;
        return (u * u + dz * dz * 1.32) / (radius * radius);
    }
}
