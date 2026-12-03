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

    record Features(Pond pond, Boulder boulder) {}

    record Boulder(int x, int z, int radiusX, int radiusZ, int height, double shear) {
        int relief(int px, int pz) {
            int dx = px - x, dz = pz - z;
            if (Math.abs(dx) > radiusX + radiusZ || Math.abs(dz) > radiusZ) return 0;
            double u = (dx + shear * dz) / radiusX, v = dz / (double) radiusZ;
            double footprint = Math.max(Math.abs(u), Math.max(Math.abs(v), (Math.abs(u) + 0.85 * Math.abs(v)) / 1.43));
            return Math.max(0, (int) Math.round(height * (1 - footprint * footprint)));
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
        Pond pond = null;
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
            }
        }
        return new Features(pond, boulder(x0, z0));
    }

    private Boulder boulder(int x0, int z0) {
        var random = random(x0 ^ 0x13579, z0);
        if (random.nextInt(3) == 0) return null;
        int x = x0 + random.nextInt(32, LOCAL - 32), z = z0 + random.nextInt(32, LOCAL - 32);
        double base = map.continuousGround(x, z);
        if (base < TectonicMountains.HILL_START + 2 || base > TectonicMountains.MOUNTAIN_START - 1) return null;
        var boulder = new Boulder(x, z, random.nextInt(3, 8), random.nextInt(2, 6),
                random.nextInt(2, 6), random.nextDouble(-0.5, 0.5));
        for (int dz = -boulder.radiusZ; dz <= boulder.radiusZ; dz++) {
            for (int dx = -boulder.radiusX - boulder.radiusZ; dx <= boulder.radiusX + boulder.radiusZ; dx++) {
                if (boulder.relief(x + dx, z + dz) == 0) continue;
                int px = x + dx, pz = z + dz;
                var sample = map.sample(px, pz);
                if (sample.buffer() < 0.98 || sample.bank() || sample.water() >= sample.ground()
                        || Math.abs(sample.ground() - base) > 5 || map.chasmWeight(px, pz) > 0
                        || map.continuousGround(px, pz) > TectonicMountains.MOUNTAIN_START) return null;
            }
        }
        return boulder;
    }

    private SplittableRandom random(int x, int z) {
        return new SplittableRandom(seed ^ x * 0x9E3779B97F4A7C15L ^ z * 0xD1B54A32D192ED03L);
    }

    private static double pondDistance(int dx, int dz, int radius) {
        double u = dx + 0.28 * dz;
        return (u * u + dz * dz * 1.32) / (radius * radius);
    }
}
