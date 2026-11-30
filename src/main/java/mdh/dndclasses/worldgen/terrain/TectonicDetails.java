package mdh.dndclasses.worldgen.terrain;

import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** Seeded block-scale landforms. Each feature ends inside its owning region. */
final class TectonicDetails {
    private static final int LOCAL = 256;
    private static final int LOCAL_SIDE = WorldTopology.DEFAULT_SIDE / LOCAL;
    private final AtomicReferenceArray<Features> regions = new AtomicReferenceArray<>(LOCAL_SIDE * LOCAL_SIDE);
    private final TectonicSnapshot map;
    private final TerrainModel climate;
    private final long seed;

    record Features(Pond pond, Rift rift) {}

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

    private static double pondDistance(int dx, int dz, int radius) {
        double u = dx + 0.28 * dz;
        return (u * u + dz * dz * 1.32) / (radius * radius);
    }
}
