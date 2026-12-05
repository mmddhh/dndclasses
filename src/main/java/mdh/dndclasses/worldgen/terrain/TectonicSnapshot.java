package mdh.dndclasses.worldgen.terrain;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** Immutable world grid shared by the preview export and the block sampler. */
public final class TectonicSnapshot {
    public static final String ID = "seed7_land60_step15";
    public static final String GENERATED = "world_seed_v1";
    public static final int SEA = 63;
    private static final int LEGACY_MAGIC = 0x444E4401;
    private static final int MAGIC = 0x444E4402;
    private static final short DRY = -65;
    private static final int[] DX = {-1, 0, 1, -1, 1, -1, 0, 1};
    private static final int[] DZ = {-1, -1, -1, 0, 0, 1, 1, 1};

    private final WorldTopology topology;
    private final float[] height;
    private final short[] water;
    private final byte[] direction, width, surface;
    private final int[] riverIndex;
    private final byte[] incoming;
    private final java.util.Map<Integer, Mouth> mouths = new java.util.HashMap<>();
    private final short[] fill;
    private final short[] riverStage;
    private final byte[] faults;
    private final TectonicFaultLines faultLines;
    static final int CHASM_FLOOR = -36;
    private final boolean[] shoreIndex;
    private final short[] lakeContourMask;
    private final TectonicLakeShores lakeShores;
    private static final int MOUTH_DEPTH = 3;
    private static final double MOUTH_LANDING = 6, MOUTH_TAPER = 8;
    private static final int BANK_WIDTH = 4;
    private static final double INV_CELL = 1.0 / 32;
    private static final int[] SIDE_X = {-1, 1, 0, 0};
    private static final int[] SIDE_Z = {0, 0, -1, 1};

    record Mouth(int x, int z, int basin, double entry, boolean outlet) {}

    Mouth mouth(int cell) { return mouths.get(cell); }

    public record Sample(int ground, int water, boolean river, boolean ocean, boolean bank,
                         double buffer, double surfaceHeight, double riverClearance) {
        Sample(int ground, int water, boolean river, boolean ocean, boolean bank, double buffer) {
            this(ground, water, river, ocean, bank, buffer, ground, 0);
        }
    }

    int gridSide() { return topology.gridSize(); }
    float elevation(int cell) { return height[cell]; }
    boolean oceanCell(int cell) { return surface[cell] == 1; }
    boolean lakeCell(int cell) { return surface[cell] == 2; }
    int faults(int cell) { return faults[cell]; }
    int riverRadius(int cell) { return width[cell]; }
    int riverDirection(int cell) { return direction[cell]; }
    boolean riverMouth(int cell) {
        int d = direction[cell];
        return surface[cell] == 0 && d >= 0
                && surface[neighbor(topology.gridSize(), cell, DX[d], DZ[d])] != 0;
    }
    static int riverDx(int direction) { return DX[direction]; }
    static int riverDz(int direction) { return DZ[direction]; }

    private TectonicSnapshot(WorldTopology topology, float[] height, short[] water,
                             byte[] direction, byte[] width, byte[] surface, byte[] faults) {
        this.topology = topology;
        this.height = height;
        this.water = water;
        this.direction = direction;
        this.width = width;
        this.surface = surface;
        this.faults = faults;
        int side = topology.gridSize();
        faultLines = new TectonicFaultLines(faults, side);
        riverIndex = new int[height.length];
        incoming = new byte[height.length];
        fill = water.clone();
        riverStage = new short[height.length];
        shoreIndex = new boolean[height.length];
        lakeContourMask = new short[height.length];
        lakeShores = new TectonicLakeShores(topology);
        for (int i = 0; i < direction.length; i++) {
            if (surface[i] == 2) {
                for (int z = -2; z <= 1; z++) for (int x = -2; x <= 1; x++) {
                    int patch = neighbor(side, i, x, z);
                    lakeContourMask[patch] |= (short) (1 << ((1 - z) * 4 + 1 - x));
                }
            }
            int d = direction[i];
            if (d < 0) continue;
            int j = neighbor(side, i, DX[d], DZ[d]);
            incoming[j] = incoming[j] == 0 ? (byte) (d + 1) : -1;
        }
        prepareFill(side);
        for (int i = 0; i < direction.length; i++) {
            if (riverMouth(i) || lakeOutlet(side, i)) {
                mouths.put(i, findMouth(side, i, surface[i] == 2));
            }
            int east = neighbor(side, i, 1, 0), south = neighbor(side, i, 0, 1);
            if (surface[i] != surface[east] || surface[i] != surface[south]) {
                for (int z = -1; z <= 1; z++) {
                    for (int x = -1; x <= 1; x++) shoreIndex[neighbor(side, i, x, z)] = true;
                }
            }
            int d = direction[i];
            if (d < 0) continue;
            for (int z = Math.min(0, DZ[d]) - 1; z <= Math.max(0, DZ[d]) + 1; z++) {
                for (int x = Math.min(0, DX[d]) - 1; x <= Math.max(0, DX[d]) + 1; x++) {
                    int j = neighbor(side, i, x, z);
                    riverIndex[j] |= 1 << ((2 - z) * 5 + 2 - x);
                }
            }
        }
    }

    private boolean lakeOutlet(int side, int cell) {
        int d = direction[cell];
        return surface[cell] == 2 && d >= 0 && surface[neighbor(side, cell, DX[d], DZ[d])] == 0;
    }

    private Mouth findMouth(int side, int cell, boolean outlet) {
        int x = cell % side * 32 + 16, z = cell / side * 32 + 16, d = direction[cell];
        int sx = DX[d], sz = DZ[d], j = neighbor(side, cell, sx, sz);
        int from = incoming[cell] > 0 ? incoming[cell] - 1 : d;
        int to = incoming[j] > 0 && direction[j] >= 0 ? direction[j] : d;
        int basin = outlet ? 70 + fill[cell] : surface[j] == 1 ? 1 : 70 + fill[j];
        // Walk from the body of water along the same curve used by the channel.
        int shoreX = outlet ? 0 : sx * 32, shoreZ = outlet ? 0 : sz * 32;
        double endX = sx * 32 + riverOffset(j, true), endZ = sz * 32 + riverOffset(j, false);
        for (int k = 1; k <= 64; k++) {
            int step = outlet ? k : 64 - k;
            double t = step / 64.0, start = t * (1 - t) * (1 - t), end = -t * t * (1 - t);
            int u = (int) Math.round(endX * ease(t) + 12 * (start * (DX[from] + sx) + end * (DX[to] + sx)));
            int v = (int) Math.round(endZ * ease(t) + 12 * (start * (DZ[from] + sz) + end * (DZ[to] + sz)));
            if (waterKind(baseline(topology.wrap(x + u), topology.wrap(z + v))) != basin) break;
            shoreX = u;
            shoreZ = v;
        }
        return new Mouth(x + shoreX, z + shoreZ, basin,
                (shoreX * sx + shoreZ * sz) / (double) (sx * sx + sz * sz), outlet);
    }

    private void prepareFill(int side) {
        int[] queue = new int[height.length];
        boolean[] seen = new boolean[height.length];
        // Equal-level connected basin cells share one stage. Separate perched basins
        // retain their own spill elevations.
        for (int start = 0; start < height.length; start++) {
            if (surface[start] != 2 || seen[start]) continue;
            int end = 1;
            queue[0] = start;
            seen[start] = true;
            int stage = water[start];
            for (int at = 0; at < end; at++) {
                int i = queue[at];
                for (int d = 0; d < SIDE_X.length; d++) {
                    int j = neighbor(side, i, SIDE_X[d], SIDE_Z[d]);
                    if (surface[j] == 2 && !seen[j] && water[j] == water[start]) {
                        seen[j] = true;
                        queue[end++] = j;
                    } else if (surface[j] != 2) {
                        stage = Math.min(stage, level(height[j]));
                    }
                }
            }
            int lakeStage = Math.max(-59, stage);
            for (int at = 0; at < end; at++) fill[queue[at]] = (short) lakeStage;
            lakeShores.add(queue, end, lakeStage, water[start], height, surface);
        }
        int count = 0;
        for (int i = 0; i < height.length; i++) {
            if (surface[i] != 0 || direction[i] < 0) queue[count++] = i;
            riverStage[i] = (short) (16 * (surface[i] != 0 ? fill[i] : Math.max(-59, level(height[i]) - 3)));
        }
        for (int at = 0; at < count; at++) {
            int j = queue[at];
            for (int d = 0; d < DX.length; d++) {
                int i = neighbor(side, j, -DX[d], -DZ[d]);
                if (surface[i] != 0 || direction[i] != d) continue;
                int downstream = riverStage[j];
                // Spread lowland drops over several dozen blocks. Where a river leaves
                // steep ground, allow a larger grade rather than cutting an immense trench.
                int excess = Math.max(0, riverStage[i] - downstream - 16 * 10);
                int grade = Math.min(64, (DX[d] == 0 || DZ[d] == 0 ? 10 : 15) + excess / 10);
                riverStage[i] = (short) (surface[j] == 0
                        ? Math.max(downstream, Math.min(riverStage[i], downstream + grade)) : downstream);
                queue[count++] = i;
            }
        }
        for (int i = 0; i < direction.length; i++) {
            if (!lakeOutlet(side, i)) continue;
            int d = direction[i], j = neighbor(side, i, DX[d], DZ[d]);
            riverStage[j] = (short) Math.max(riverStage[j], riverStage[i] - 7);
        }
        // Keep the spillway tied to the lake and spread any excess drop downstream.
        // Confluences inherit the same stage from each incoming reach at the join.
        for (int at = count - 1; at >= 0; at--) {
            int i = queue[at], d = direction[i];
            if (surface[i] != 0 || d < 0) continue;
            int j = neighbor(side, i, DX[d], DZ[d]);
            if (surface[j] != 0 || direction[j] < 0) continue;
            int limit = DX[d] == 0 || DZ[d] == 0 ? 10 : 15;
            int difference = riverStage[i] - riverStage[j];
            // Preserve steep reaches already fitted in the downstream-to-upstream pass.
            int naturalGrade = (int) Math.max(0, 16 * (height[i] - height[j]));
            limit = Math.min(64, Math.max(limit, naturalGrade));
            if (difference > limit) riverStage[j] = (short) (riverStage[i] - limit);
        }
        for (int at = 0; at < count; at++) {
            int j = queue[at];
            for (int d = 0; d < DX.length; d++) {
                int i = neighbor(side, j, -DX[d], -DZ[d]);
                if (surface[i] == 0 && direction[i] == d) {
                    riverStage[i] = (short) Math.max(riverStage[i], riverStage[j]);
                }
            }
        }
    }

    public static TectonicSnapshot load(String id) {
        if (!ID.equals(id)) throw new IllegalArgumentException("Unknown terrain snapshot: " + id);
        return Bundled.MAP;
    }

    public static TectonicSnapshot loadOrGenerate(Path saveRoot, long seed) {
        Path dir = saveRoot.resolve("data").resolve("dndclasses");
        Path file = dir.resolve("world_seed_v2-" + seed + ".bin.gz");
        var logger = System.getLogger(TectonicSnapshot.class.getName());
        try {
            if (Files.exists(file)) {
                try (InputStream in = Files.newInputStream(file)) {
                    return read(in);
                }
            }
            logger.log(System.Logger.Level.INFO, "Generating tectonic world for seed " + seed);
            TectonicSnapshot map = TectonicPrototype.generateWorld(seed, step ->
                    logger.log(System.Logger.Level.INFO, "Tectonic world " + seed + " round " + step + "/15"));
            Files.createDirectories(dir);
            Path pending = Files.createTempFile(dir, GENERATED, ".tmp");
            try {
                write(pending, map);
                Files.move(pending, file, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(pending);
            }
            return map;
        } catch (IOException e) {
            throw new UncheckedIOException("Could not load or save tectonic world " + file, e);
        }
    }

    private static final class Bundled {
        static final TectonicSnapshot MAP = loadBundled();
    }

    private static TectonicSnapshot loadBundled() {
        String resource = "/data/dndclasses/tectonic/" + ID + ".bin.gz";
        try (InputStream in = TectonicSnapshot.class.getResourceAsStream(resource)) {
            if (in == null) throw new FileNotFoundException(resource);
            return read(in);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not load " + resource, e);
        }
    }

    public static TectonicSnapshot read(InputStream source) throws IOException {
        try (var in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(source)))) {
            int magic = in.readInt();
            if ((magic != MAGIC && magic != LEGACY_MAGIC)
                    || in.readInt() != WorldTopology.DEFAULT_SIDE || in.readInt() != 32) {
                throw new IOException("Unsupported tectonic snapshot");
            }
            var topology = new WorldTopology(WorldTopology.DEFAULT_SIDE, 32);
            int size = topology.gridSize() * topology.gridSize();
            float[] height = new float[size];
            short[] water = new short[size];
            byte[] direction = new byte[size], width = new byte[size], surface = new byte[size];
            byte[] faults = new byte[size];
            for (int i = 0; i < size; i++) {
                height[i] = in.readFloat();
                water[i] = in.readShort();
                direction[i] = in.readByte();
                width[i] = in.readByte();
                surface[i] = in.readByte();
                if (!Float.isFinite(height[i]) || direction[i] < -1 || direction[i] >= DX.length
                        || width[i] < 0 || width[i] > 10 || surface[i] < 0 || surface[i] > 2) {
                    throw new IOException("Invalid snapshot cell " + i);
                }
            }
            if (magic == MAGIC) in.readFully(faults);
            for (byte flags : faults) {
                if ((flags & ~3) != 0) throw new IOException("Invalid tectonic fault flags");
            }
            if (in.read() != -1) throw new IOException("Trailing snapshot data");
            return new TectonicSnapshot(topology, height, water, direction, width, surface, faults);
        }
    }

    static void write(Path file, TectonicSnapshot map) throws IOException {
        try (var out = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(file))))) {
            out.writeInt(MAGIC);
            out.writeInt(map.topology.sideBlocks());
            out.writeInt(map.topology.cellSize());
            for (int i = 0; i < map.height.length; i++) {
                out.writeFloat(map.height[i]);
                out.writeShort(map.water[i]);
                out.writeByte(map.direction[i]);
                out.writeByte(map.width[i]);
                out.writeByte(map.surface[i]);
            }
            out.write(map.faults);
        }
    }

    static TectonicSnapshot from(double[] terrain, boolean[] sea, double[] lakeLevel, PreviewHydrology.Result rivers,
                                 byte[] faults) {
        var topology = new WorldTopology(WorldTopology.DEFAULT_SIDE, 32);
        int side = topology.gridSize(), size = terrain.length;
        float[] height = new float[size];
        short[] water = new short[size];
        Arrays.fill(water, DRY);
        byte[] direction = new byte[size], width = new byte[size], surface = new byte[size];
        Arrays.fill(direction, (byte) -1);
        int[] queue = new int[size];
        int tail = 0;
        for (int i = 0; i < size; i++) {
            height[i] = (float) terrain[i];
            if (sea[i]) {
                surface[i] = 1;
                water[i] = SEA;
            } else if (Double.isFinite(lakeLevel[i])) {
                surface[i] = 2;
                water[i] = level(lakeLevel[i]);
            }
            if (rivers.channel()[i]) {
                int j = rivers.receiver()[i];
                for (byte d = 0; d < DX.length; d++) {
                    if (neighbor(side, i, DX[d], DZ[d]) == j) direction[i] = d;
                }
                if (direction[i] < 0) throw new IllegalStateException("Nonlocal river edge: " + i);
                width[i] = (byte) Math.round(2 + 8 * Math.min(1, rivers.discharge()[i] / PreviewHydrology.MAIN_FLOW));
            }
            // A channel ending on an unmarked basin floor still needs a receiving column.
            if (surface[i] != 0 || !rivers.channel()[i]) queue[tail++] = i;
        }
        for (int head = 0; head < tail; head++) {
            int downstream = queue[head];
            int bottom = water[downstream] == DRY ? level(terrain[downstream]) : water[downstream];
            for (int d = 0; d < DX.length; d++) {
                int i = neighbor(side, downstream, -DX[d], -DZ[d]);
                if (direction[i] != d || water[i] != DRY) continue;
                water[i] = (short) Math.max(bottom, Math.min(bottom + 12, level(terrain[i])));
                queue[tail++] = i;
            }
        }
        for (int i = 0; i < size; i++) {
            if (width[i] > 0 && water[i] == DRY) throw new IllegalStateException("Unresolved river level: " + i);
        }
        return new TectonicSnapshot(topology, height, water, direction, width, surface, faults);
    }

    double chasmWeight(int x, int z) { return faultLines.weight(x, z); }
    TectonicFaultLines.Rift rift(int x, int z) { return faultLines.rift(x, z); }
    TectonicFaultLines.Rift rift(int x, int z, boolean legacy) { return faultLines.rift(x, z, legacy); }

    double riftWaterBuffer(int x, int z) {
        int side = topology.gridSize(), cell = (z >> 5) * side + (x >> 5);
        if (!shoreIndex[cell]) return 1;
        double limit = 1;
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            if (surface[neighbor(side, cell, dx, dz)] == 0) continue;
            double distance = Math.hypot((x & 31) - 16 - dx * 32, (z & 31) - 16 - dz * 32);
            double t = clamp((distance - 24) / 24);
            limit = Math.min(limit, t * t * (3 - 2 * t));
        }
        return limit;
    }

    TectonicFaultLines.View faultView() { return faultLines.view(); }
    TectonicFaultLines.View riftView() { return faultLines.riftView(); }

    int alpineLakeLevel(int cell) {
        return surface[cell] == 2 && fill[cell] >= 100 ? fill[cell] : DRY;
    }

    double alpineBasinWall(int x, int z, double ground) {
        int side = topology.gridSize(), cell = (z >> 5) * side + (x >> 5);
        if (!shoreIndex[cell]) return 0;
        double weight = 0;
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            int stage = alpineLakeLevel(neighbor(side, cell, dx, dz));
            if (stage == DRY || ground <= stage + 8) continue;
            double u = (x & 31) - 16 - 32 * dx, v = (z & 31) - 16 - 32 * dz;
            double t = clamp((48 * 48 - u * u - v * v) / (48 * 48 - 24 * 24));
            weight = Math.max(weight, t * t * (3 - 2 * t) * clamp((ground - stage - 8) / 26.0));
        }
        return weight;
    }

    private static short level(double relative) {
        return (short) Math.max(-60, Math.min(440, SEA + Math.round(relative)));
    }

    public Sample sample(int x, int z) {
        int wx = topology.wrap(x), wz = topology.wrap(z);
        long baseline = baseline(wx, wz);
        double baseHeight = Float.intBitsToFloat((int) baseline);
        int ground = (int) Math.round(baseHeight);
        int basin = waterKind(baseline);
        int side = topology.gridSize(), nearest = (wz >> 5) * side + (wx >> 5);
        int stage = DRY, depth = 0;
        double channelStage = DRY;
        double edge = 32;
        double mouthCarve = 0, outletCarve = 0;
        boolean deepApproach = false;
        for (int candidates = riverIndex[nearest]; candidates != 0; candidates &= candidates - 1) {
            int bit = Integer.numberOfTrailingZeros(candidates);
            int dx = bit % 5 - 2, dz = bit / 5 - 2;
            int i = neighbor(side, nearest, dx, dz), d = direction[i];
            int rx = (wx & 31) - 16 - dx * 32, rz = (wz & 31) - 16 - dz * 32;
            int sx = DX[d], sz = DZ[d];
            if (rx < Math.min(0, sx * 32) - 46 || rx > Math.max(0, sx * 32) + 46
                    || rz < Math.min(0, sz * 32) - 46 || rz > Math.max(0, sz * 32) + 46) continue;
            int j = neighbor(side, i, sx, sz);
            int from = incoming[i] > 0 ? incoming[i] - 1 : d;
            int to = incoming[j] > 0 && direction[j] >= 0 ? direction[j] : d;
            double startX = riverOffset(i, true), startZ = riverOffset(i, false);
            double endX = sx * 32 + riverOffset(j, true), endZ = sz * 32 + riverOffset(j, false);
            double vx0 = endX - startX, vz0 = endZ - startZ;
            double mx = 12.0 * (DX[from] + sx), mz = 12.0 * (DZ[from] + sz);
            double nx = 12.0 * (DX[to] + sx), nz = 12.0 * (DZ[to] + sz);
            double ax = mx + nx - 2 * vx0, az = mz + nz - 2 * vz0;
            double bx = 3 * vx0 - 2 * mx - nx, bz = 3 * vz0 - 2 * mz - nz;
            double t = clamp((rx * sx + rz * sz) * INV_CELL / (sx * sx + sz * sz));
            for (int step = 0; step < 4; step++) {
                double ex = ((ax * t + bx) * t + mx) * t + startX - rx;
                double ez = ((az * t + bz) * t + mz) * t + startZ - rz;
                double vx = (3 * ax * t + 2 * bx) * t + mx, vz = (3 * az * t + 2 * bz) * t + mz;
                t = clamp(t - (ex * vx + ez * vz) / Math.max(128, vx * vx + vz * vz
                        + ex * (6 * ax * t + 2 * bx) + ez * (6 * az * t + 2 * bz)));
            }
            double ex = rx - (((ax * t + bx) * t + mx) * t + startX);
            double ez = rz - (((az * t + bz) * t + mz) * t + startZ);
            int endWidth = width[j] > 0 ? width[j] : width[i];
            double radius = lerp(channelWidth(i, width[i]), channelWidth(j, endWidth), t * t * (3 - 2 * t));
            double squared = ex * ex + ez * ez;
            double distance = Math.sqrt(squared) - radius;
            double along = (rx * sx + rz * sz) / (double) (sx * sx + sz * sz);
            Mouth mouth = null;
            if (distance <= 0 && (surface[i] != 0 || surface[j] != 0)) {
                mouth = mouths.get(i);
                if (mouth != null) {
                    double offset = along - mouth.entry;
                    double core = ease(clamp((1 - squared / (radius * radius)) / 0.55));
                    if (basin == mouth.basin) {
                        double taper = 1 - ease(clamp(((mouth.outlet ? -offset : offset) - MOUTH_LANDING) / MOUTH_TAPER));
                        if (mouth.outlet) outletCarve = Math.max(outletCarve, core * taper);
                        else mouthCarve = Math.max(mouthCarve, core * taper);
                    } else if (basin == 0 && Math.abs(offset) <= MOUTH_LANDING && core >= 0.75) {
                        deepApproach = true;
                    }
                }
            }
            if (distance >= edge) continue;
            edge = distance;
            double stageProgress = t;
            if (lakeOutlet(side, i)) {
                if (mouth == null) mouth = mouths.get(i);
                double end = (endX * sx + endZ * sz) / (sx * sx + sz * sz);
                stageProgress = clamp((along - mouth.entry) / Math.max(1, end - mouth.entry));
            }
            channelStage = lerp(riverStage[i], riverStage[j], stageProgress) / 16.0;
            stage = (int) Math.round(channelStage);
            depth = 1 + (int) Math.round(Math.max(0, 1 - squared / (radius * radius)) * (2 + radius * 0.45));
        }
        if (basin != 0) {
            int wet = basin == 1 ? SEA : basin - 70;
            int bed = Math.min(ground, wet - 1);
            int extra = (int) Math.round(Math.max(Math.max(0, MOUTH_DEPTH - (wet - bed)) * mouthCarve,
                    Math.max(0, MOUTH_DEPTH + 1 - (wet - bed)) * outletCarve));
            bed = Math.max(-63, bed - extra);
            return new Sample(bed, wet, false, basin == 1, basin != 1 || bed >= wet - 5, 0);
        }
        if (edge <= 0) {
            if (deepApproach) depth = Math.max(MOUTH_DEPTH, depth);
            return new Sample(Math.max(-63, stage - depth), stage, true, false, true, 0);
        }
        int shoreStage = shoreIndex[nearest] ? shoreStage(wx, wz) : DRY;
        boolean shore = shoreStage != DRY;
        double surfaceHeight = baseHeight;
        if (stage != DRY) {
            // Let the natural slope meet the grade wherever it can, without pulling
            // every contour within a fixed-width strip toward the channel.
            double outerGrade = channelStage + 0.52 * edge;
            double toeGrade = channelStage - 0.27 * edge;
            double graded = smoothMin(smoothMax(baseHeight, toeGrade), outerGrade);
            surfaceHeight = lerp(graded, baseHeight, ease(clamp((edge - 24) / 8)));
            if (edge <= 1.5) surfaceHeight = Math.max(stage, surfaceHeight);
        }
        if (shore && stage == DRY) surfaceHeight = baseHeight;
        // High bits carry the same shoreline blend used for the physical shore profile.
        double landBlend = (baseline >>> 48) / 65535.0;
        return new Sample((int) Math.round(surfaceHeight), DRY, false, false, edge <= BANK_WIDTH || shore,
                Math.min(landBlend, clamp((edge - BANK_WIDTH) / 26)), surfaceHeight,
                ease(clamp((edge - BANK_WIDTH) / 12)));
    }

    private double riverOffset(int cell, boolean east) {
        if (incoming[cell] < 0 || surface[cell] != 0 || riverMouth(cell)) return 0;
        int side = topology.gridSize();
        int x = cell % side * 32 + 16, z = cell / side * 32 + 16;
        return 5 * shoreNoise(east ? z : x, east ? x : topology.wrap(z + 197), 128);
    }

    private double channelWidth(int cell, int radius) {
        int side = topology.gridSize();
        return Math.max(2, radius * (1 + 0.10 * shoreNoise(cell % side * 32 + 16, cell / side * 32 + 16, 256)));
    }

    int naturalGround(int x, int z) {
        return Math.round(Float.intBitsToFloat((int) baseline(topology.wrap(x), topology.wrap(z))));
    }

    double lakeShoreElevation(int x, int z, double ground, double riverProtection) {
        return lakeShores.elevation(x, z, ground, riverProtection);
    }

    java.util.List<TectonicLakeShores.Volcano> volcanicLakes() { return lakeShores.volcanoes(); }

    double continuousGround(int x, int z) {
        int ax = topology.wrap(x - 16), az = topology.wrap(z - 16);
        int side = topology.gridSize(), a = (az >> 5) * side + (ax >> 5);
        int b = neighbor(side, a, 1, 0), c = neighbor(side, a, 0, 1), d = neighbor(side, a, 1, 1);
        return SEA + interpolate(height[a], height[b], height[c], height[d], (ax & 31) * INV_CELL, (az & 31) * INV_CELL);
    }

    boolean nearSurfaceWater(int x, int z) {
        int i = (topology.wrap(z) >> 5) * topology.gridSize() + (topology.wrap(x) >> 5);
        return surface[i] != 0 || shoreIndex[i] || riverIndex[i] != 0;
    }

    private long baseline(int x, int z) {
        int side = topology.gridSize();
        int ax = x >= 16 ? x - 16 : x + topology.sideBlocks() - 16;
        int az = z >= 16 ? z - 16 : z + topology.sideBlocks() - 16;
        int row = (az >> 5) * side, col = ax >> 5;
        int east = col + 1 == side ? 0 : col + 1, south = row + side == height.length ? 0 : row + side;
        int a = row + col, b = row + east, c = south + col, d = south + east;
        double tx = (ax & 31) * INV_CELL, tz = (az & 31) * INV_CELL;
        double ground = Math.max(-60, Math.min(440, SEA + interpolate(height[a], height[b], height[c], height[d], tx, tz)));
        int kind = 0;
        double landBlend = 1;
        boolean coast = surface[a] == 1 || surface[b] == 1 || surface[c] == 1 || surface[d] == 1;
        if (coast) {
            double roughness = shoreNoise(x, z, 32) * 0.75;
            double margin = interpolate(coast(a), coast(b), coast(c), coast(d), tx, tz) + roughness;
            if (margin < 0) {
                return packBaseline(1, Math.min(ground, SEA - 1));
            }
            landBlend = ease(clamp(margin / 12));
            ground = lerp(SEA, Math.max(ground, SEA), landBlend);
        }
        // The lake and dry apron share the full cubic support. Checking only
        // the four central samples would cut the graded apron off at a grid line.
        int mask = Short.toUnsignedInt(lakeContourMask[a]);
        if (mask != 0) {
            double contour = 0, greatest = 0;
            int dominant = a;
            for (; mask != 0; mask &= mask - 1) {
                int bit = Integer.numberOfTrailingZeros(mask), u = bit % 4 - 1, v = bit / 4 - 1;
                double weight = cubicWeight(tx - u) * cubicWeight(tz - v);
                contour += weight;
                if (weight > greatest) {
                    dominant = neighbor(side, a, u, v);
                    greatest = weight;
                }
            }
            if (contour > 0) {
                // Retain single-cell lakes: on its own the cubic kernel can erase
                // their center. This linear contribution reaches zero continuously.
                double local = interpolate(surface[a] == 2 ? 1 : 0, surface[b] == 2 ? 1 : 0,
                        surface[c] == 2 ? 1 : 0, surface[d] == 2 ? 1 : 0, tx, tz);
                contour = lerp(local, contour, 0.79);
                int stage = fill[dominant];
                double threshold = 0.47 - 0.12 * shoreNoise(x, z, 64) - 0.055 * shoreNoise(x, z, 32)
                        + 0.14 * clamp((ground - stage) / 24);
                double margin = contour - threshold;
                if (margin > 0) {
                    kind = 70 + stage;
                    // One signed contour defines both the waterline and a monotone shelf.
                    // Do not let the underlying relief punch holes or ridges into the shelf.
                    double depth = 1 + margin * 12;
                    double deep = clamp((contour - 0.76) / 0.24);
                    ground = Math.max(-63, Math.round(stage - lerp(depth,
                            Math.max(depth, stage - Math.round(ground)), deep * deep)));
                } else {
                    double blend = ease(1 - contour / threshold);
                    ground = lerp(stage, ground, blend);
                    landBlend = Math.min(landBlend, blend);
                }
            }
        }
        return packBaseline(kind, ground) | (Math.round(65535 * landBlend) << 48);
    }

    private static double cubicWeight(double distance) {
        double r = Math.abs(distance);
        if (r >= 1) {
            double t = 2 - r;
            return t > 0 ? t * t * t / 6 : 0;
        }
        return (4 - 6 * r * r + 3 * r * r * r) / 6;
    }

    private static long packBaseline(int kind, double ground) {
        return ((long) kind << 32) | Integer.toUnsignedLong(Float.floatToRawIntBits((float) ground));
    }

    private static int waterKind(long baseline) { return (int) ((baseline >>> 32) & 0xffff); }
    private static double ease(double t) { return t * t * (3 - 2 * t); }

    private static double clamp(double t) { return Math.min(1, Math.max(0, t)); }

    private static double smoothMin(double a, double b) {
        double overlap = Math.max(0, 2 - Math.abs(a - b));
        return Math.min(a, b) - overlap * overlap / 8;
    }

    private static double smoothMax(double a, double b) { return -smoothMin(-a, -b); }

    private int shoreStage(int x, int z) {
        int stage = DRY;
        for (int d = 0; d < SIDE_X.length; d++) {
            for (int distance = 1; distance <= BANK_WIDTH; distance++) {
                int kind = waterKind(baseline(topology.wrap(x + SIDE_X[d] * distance),
                        topology.wrap(z + SIDE_Z[d] * distance)));
                if (kind == 0) continue;
                stage = Math.max(stage, kind == 1 ? SEA : kind - 70);
                break;
            }
        }
        return stage;
    }

    private static double shoreNoise(int x, int z, int spacing) {
        int a = x / spacing, b = z / spacing, period = WorldTopology.DEFAULT_SIDE / spacing;
        int east = (a + 1) % period, south = (b + 1) % period;
        double u = (x % spacing) / (double) spacing, v = (z % spacing) / (double) spacing;
        return interpolate(shoreHash(a, b), shoreHash(east, b), shoreHash(a, south), shoreHash(east, south),
                u * u * (3 - 2 * u), v * v * (3 - 2 * v));
    }

    private static double shoreHash(int x, int z) {
        int n = (x * 0x9e3779b9 ^ z * 0x85ebca6b);
        n = (n ^ (n >>> 16)) * 0x7feb352d;
        return ((n ^ (n >>> 15)) >>> 22) / 512.0 - 1;
    }

    // Non-ocean lowlands remain dry across the continuous shoreline contour.
    private double coast(int cell) {
        return surface[cell] == 1 ? Math.min(-0.5, height[cell]) : Math.max(0.5, height[cell]);
    }

    private static double interpolate(double a, double b, double c, double d, double x, double z) {
        return lerp(lerp(a, b, x), lerp(c, d, x), z);
    }

    private static double lerp(double a, double b, double t) { return a + (b - a) * t; }

    private static int neighbor(int side, int i, int dx, int dz) {
        return Math.floorMod(i / side + dz, side) * side + Math.floorMod(i % side + dx, side);
    }
}
