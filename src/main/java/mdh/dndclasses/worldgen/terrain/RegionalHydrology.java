package mdh.dndclasses.worldgen.terrain;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * TFC-style lazy regional hydrology: a 4096-block region is sampled, drained and cached on demand.
 * The chunk generator never needs a globally baked river network.
 */
public final class RegionalHydrology {

    private static final int REGION_BLOCKS = 4_096;
    private static final int CELL_BLOCKS = 64;
    private static final WorldTopology TOPOLOGY = WorldTopology.standard();
    private static final int SIDE = TOPOLOGY.sideBlocks();
    private static final int REGIONS = (SIDE + REGION_BLOCKS - 1) / REGION_BLOCKS;
    private static final int EDGE_MARGIN = CELL_BLOCKS * 4;
    private static final int BUCKET_BLOCKS = 128;
    private static final int CACHE_SIZE = 64;

    public record Hit(int widthBlocks, double distance, int waterLevel, boolean lake) {
    }

    record PreviewPoint(int x, int z) {}

    /** Visit channel centers and lake cells in the same region cache that hit() uses. */
    static void previewPoints(int x, int z, long seed, TerrainStyle style,
                              java.util.function.Consumer<PreviewPoint> consumer) {
        int rx = TOPOLOGY.wrap(x) / REGION_BLOCKS, rz = TOPOLOGY.wrap(z) / REGION_BLOCKS;
        Region source = region(new RegionKey(seed, style, rx, rz));
        var segments = new java.util.HashSet<Segment>();
        for (var bucket : source.buckets().values()) {
            for (var segment : bucket) {
                if (!segments.add(segment)) continue;
                consumer.accept(new PreviewPoint((int) Math.round((segment.x1() + segment.x2()) / 2),
                        (int) Math.round((segment.z1() + segment.z2()) / 2)));
            }
        }
        for (long cell : source.lakes().keySet()) {
            consumer.accept(new PreviewPoint((int) (cell >> 32) * CELL_BLOCKS + CELL_BLOCKS / 2,
                    (int) cell * CELL_BLOCKS + CELL_BLOCKS / 2));
        }
    }

    static long previewRegion(int x, int z) {
        return key(TOPOLOGY.wrap(x) / REGION_BLOCKS, TOPOLOGY.wrap(z) / REGION_BLOCKS);
    }

    private record Segment(double x1, double z1, double x2, double z2, int width,
                           double startLevel, double endLevel) {
    }

    private record RegionKey(long seed, TerrainStyle style, int x, int z) {
    }

    private record Region(Map<Long, List<Segment>> buckets, Map<Long, Integer> lakes) {
        List<Segment> near(int x, int z) {
            return buckets.getOrDefault(key(Math.floorDiv(x, BUCKET_BLOCKS),
                    Math.floorDiv(z, BUCKET_BLOCKS)), List.of());
        }
    }

    private static final Map<RegionKey, CompletableFuture<Region>> CACHE =
            new LinkedHashMap<>(CACHE_SIZE, 0.75f, true);

    private RegionalHydrology() {
    }

    public static Hit hit(int x, int z, long seed) {
        return hit(x, z, seed, Integer.MAX_VALUE, TerrainStyle.INITIAL);
    }

    static Hit hit(int x, int z, long seed, int ground) {
        return hit(x, z, seed, ground, TerrainStyle.INITIAL);
    }

    static Hit hit(int x, int z, long seed, int ground, TerrainStyle style) {
        int wx = TOPOLOGY.wrap(x);
        int wz = TOPOLOGY.wrap(z);
        Segment best = null;
        double bestDistanceSq = Double.POSITIVE_INFINITY;
        double bestT = 0.0D;
        for (int rz = regionAt(wz - EDGE_MARGIN); rz <= regionAt(wz + EDGE_MARGIN); rz++) {
            for (int rx = regionAt(wx - EDGE_MARGIN); rx <= regionAt(wx + EDGE_MARGIN); rx++) {
                int px = wx - Math.floorDiv(rx, REGIONS) * SIDE;
                int pz = wz - Math.floorDiv(rz, REGIONS) * SIDE;
                Region region = region(new RegionKey(seed, style, Math.floorMod(rx, REGIONS),
                        Math.floorMod(rz, REGIONS)));
                Integer lake = region.lakes().get(key(Math.floorDiv(px, CELL_BLOCKS),
                        Math.floorDiv(pz, CELL_BLOCKS)));
                if (lake != null && ground < lake) return new Hit(0, 0.0D, lake, true);
                for (Segment segment : region.near(px, pz)) {
                    double t = projection(px, pz, segment);
                    double dx = px - (segment.x1() + t * (segment.x2() - segment.x1()));
                    double dz = pz - (segment.z1() + t * (segment.z2() - segment.z1()));
                    double distance = dx * dx + dz * dz;
                    double radius = segment.width() * 0.5D;
                    if (distance <= radius * radius && distance < bestDistanceSq) {
                        best = segment;
                        bestDistanceSq = distance;
                        bestT = t;
                    }
                }
            }
        }
        return best == null ? null : new Hit(best.width(), Math.sqrt(bestDistanceSq),
                (int) Math.floor(best.startLevel() + bestT * (best.endLevel() - best.startLevel())), false);
    }

    private static int regionAt(int coordinate) {
        return Math.floorDiv(coordinate, SIDE) * REGIONS + TOPOLOGY.wrap(coordinate) / REGION_BLOCKS;
    }

    private static CompletableFuture<Region> cachedRegion(RegionKey key, CompletableFuture<Region> pending) {
        synchronized (CACHE) {
            return CACHE.computeIfAbsent(key, ignored -> pending);
        }
    }

    private static Region region(RegionKey key) {
        synchronized (CACHE) {
            CompletableFuture<Region> existing = CACHE.get(key);
            if (existing != null && existing.isDone()) {
                return existing.join();
            }
        }
        CompletableFuture<Region> pending = new CompletableFuture<>();
        CompletableFuture<Region> result = cachedRegion(key, pending);
        if (result == pending) {
            try {
                pending.complete(build(key.x(), key.z(), key.seed(), key.style()));
            } catch (RuntimeException | Error failure) {
                pending.completeExceptionally(failure);
                synchronized (CACHE) {
                    CACHE.remove(key, pending);
                }
                throw failure;
            }
            synchronized (CACHE) {
                var entries = CACHE.entrySet().iterator();
                while (CACHE.size() > CACHE_SIZE && entries.hasNext()) {
                    if (entries.next().getValue().isDone()) {
                        entries.remove();
                    }
                }
            }
        }
        return result.join();
    }

    private static Region build(int regionX, int regionZ, long seed, TerrainStyle style) {
        TerrainDensity density = new TerrainDensity(TOPOLOGY, seed, style);
        TerrainModel climate = new TerrainModel(TOPOLOGY, seed);
        int baseX = regionX * REGION_BLOCKS;
        int baseZ = regionZ * REGION_BLOCKS;
        int width = Math.min(REGION_BLOCKS, SIDE - baseX) / CELL_BLOCKS + 2;
        int depth = Math.min(REGION_BLOCKS, SIDE - baseZ) / CELL_BLOCKS + 2;
        short[] heights = new short[width * depth];
        boolean[] water = new boolean[width * depth];
        double[] wetness = new double[width * depth];
        for (int gz = 0; gz < depth; gz++) {
            for (int gx = 0; gx < width; gx++) {
                int x = baseX + (gx - 1) * CELL_BLOCKS + CELL_BLOCKS / 2;
                int z = baseZ + (gz - 1) * CELL_BLOCKS + CELL_BLOCKS / 2;
                int height = density.surfaceHeight(x, z);
                int index = gz * width + gx;
                heights[index] = (short) height;
                water[index] = height < TerrainModel.SEA_LEVEL;
                wetness[index] = water[index] ? 0.0D : climate.humidity(x, z, height)
                        - Math.max(0.0D, climate.temperature(x, z, height) - 20.0D) * 0.012D;
                wetness[index] = Math.max(0.0D, wetness[index]);
            }
        }
        D8Hydrology.Result result = D8Hydrology.computeRegion(width, depth, heights, water, wetness);
        Map<Long, List<Segment>> buckets = new HashMap<>();
        Map<Long, Integer> lakes = new HashMap<>();
        int[] levels = new int[heights.length];
        for (int i : result.downstreamFirst()) {
            int natural = Math.max(TerrainModel.SEA_LEVEL, heights[i]);
            int next = result.receiver()[i];
            if (result.lake()[i]) {
                levels[i] = result.lakeLevel()[i] - 1;
                lakes.put(key(baseX / CELL_BLOCKS + i % width - 1,
                        baseZ / CELL_BLOCKS + i / width - 1), levels[i]);
            } else {
                levels[i] = next < 0 ? natural
                        : Math.max(levels[next], Math.min(natural, levels[next] + 1));
            }
        }
        for (RiverPath path : result.paths()) {
            int count = path.points().size();
            for (int i = 1; i < count; i++) {
                RiverPath.Node a = path.points().get(i - 1);
                RiverPath.Node b = path.points().get(i);
                double x1 = baseX + (a.x() - 1 + 0.5D) * CELL_BLOCKS;
                double z1 = baseZ + (a.z() - 1 + 0.5D) * CELL_BLOCKS;
                double x2 = baseX + (b.x() - 1 + 0.5D) * CELL_BLOCKS;
                double z2 = baseZ + (b.z() - 1 + 0.5D) * CELL_BLOCKS;
                double dx = x2 - x1;
                double dz = z2 - z1;
                double length = Math.sqrt(dx * dx + dz * dz);
                int ia = a.z() * width + a.x();
                int ib = b.z() * width + b.x();
                double middleLevel = (levels[ia] + levels[ib]) * 0.5D;
                double meander = Math.sin(x1 * 0.013D + z1 * 0.017D)
                        * Math.min(26.0D, length * 0.18D);
                double mx = (x1 + x2) * 0.5D - dz / Math.max(1.0D, length) * meander;
                double mz = (z1 + z2) * 0.5D + dx / Math.max(1.0D, length) * meander;
                if (length == 0.0D) continue;
                int startWidth = channelWidth(result.flow()[ia]);
                int endWidth = result.river()[ib] ? channelWidth(result.flow()[ib]) : startWidth;
                index(buckets, new Segment(x1, z1, mx, mz, startWidth, levels[ia], middleLevel));
                index(buckets, new Segment(mx, mz, x2, z2, endWidth, middleLevel, levels[ib]));
            }
        }
        return new Region(buckets, lakes);
    }

    private static int channelWidth(int flow) {
        return Math.min(64, 4 + (int) Math.sqrt(flow * 0.5D));
    }

    private static void index(Map<Long, List<Segment>> buckets, Segment segment) {
        double radius = segment.width() * 0.5D;
        int minX = bucket(Math.min(segment.x1(), segment.x2()) - radius);
        int maxX = bucket(Math.max(segment.x1(), segment.x2()) + radius);
        int minZ = bucket(Math.min(segment.z1(), segment.z2()) - radius);
        int maxZ = bucket(Math.max(segment.z1(), segment.z2()) + radius);
        for (int z = minZ; z <= maxZ; z++) {
            for (int x = minX; x <= maxX; x++) {
                buckets.computeIfAbsent(key(x, z), ignored -> new ArrayList<>()).add(segment);
            }
        }
    }

    private static int bucket(double coordinate) {
        return (int) Math.floor(coordinate / BUCKET_BLOCKS);
    }

    private static double projection(int px, int pz, Segment segment) {
        double dx = segment.x2() - segment.x1();
        double dz = segment.z2() - segment.z1();
        double lengthSq = dx * dx + dz * dz;
        double t = lengthSq == 0.0D ? 0.0D
                : (((px - segment.x1()) * dx + (pz - segment.z1()) * dz) / lengthSq);
        return Math.max(0.0D, Math.min(1.0D, t));
    }

    private static long key(int x, int z) {
        return ((long) x << 32) ^ (z & 0xFFFFFFFFL);
    }

    public static void clear() {
        synchronized (CACHE) {
            CACHE.clear();
        }
    }
}
