package mdh.dndclasses.worldgen.terrain;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Thins the whole mountain footprint once, rather than finding a new crest in each column. */
final class TectonicRidgeLines {
    private static final int[] X = {0, 1, 1, 1, 0, -1, -1, -1};
    private static final int[] Z = {-1, -1, 0, 1, 1, 1, 0, -1};
    private static final int REACH = 80;
    private final Map<Integer, List<Segment>> buckets = new HashMap<>();
    private final int side;
    private final WorldTopology topology;

    record Profile(double relief, double distance) {}
    private record Segment(int x, int z, int dx, int dz, double a, double b) {}

    TectonicRidgeLines(short[] distance, int side) {
        this.side = side;
        topology = new WorldTopology(side * 32, 32);
        boolean[] line = new boolean[distance.length];
        int count = 0;
        for (int i = 0; i < distance.length; i++) {
            if (distance[i] != 0) { line[i] = true; count++; }
        }
        int[] cells = new int[count], remove = new int[count];
        for (int i = 0, at = 0; i < line.length; i++) if (line[i]) cells[at++] = i;
        boolean changed;
        do {
            changed = false;
            for (int phase = 0; phase < 2; phase++) {
                int n = 0;
                for (int at = 0; at < count; at++) {
                    int i = cells[at];
                    if (!line[i]) continue;
                    int mask = 0;
                    for (int d = 0; d < 8; d++) if (line[neighbor(i, d)]) mask |= 1 << d;
                    int degree = Integer.bitCount(mask);
                    int turn = Integer.bitCount(mask & ~((mask << 1) | (mask >>> 7)));
                    int first = phase == 0 ? 0x15 : 0x45, second = phase == 0 ? 0x54 : 0x51;
                    if (degree >= 2 && degree <= 6 && turn == 1
                            && (mask & first) != first && (mask & second) != second) remove[n++] = i;
                }
                for (int j = 0; j < n; j++) line[remove[j]] = false;
                changed |= n > 0;
            }
            if (changed) {
                int live = 0;
                for (int j = 0; j < count; j++) if (line[cells[j]]) cells[live++] = cells[j];
                count = live;
            }
        } while (changed);
        for (int at = 0; at < count; at++) {
            int i = cells[at], x = (i % side) * 32 + 16, z = (i / side) * 32 + 16;
            for (int d = 2; d <= 5; d++) {
                int j = neighbor(i, d);
                if (!line[j]) continue;
                if ((d & 1) != 0 && (line[neighbor(i, d - 1)] || line[neighbor(i, d + 1)])) continue;
                add(new Segment(x, z, X[d] * 32, Z[d] * 32, height(distance[i]), height(distance[j])));
            }
        }
    }

    private static double height(short radius) {
        return 126 * Math.tanh(TectonicMountains.FACE * Math.max(0, radius * 3.2 - 16) / 126);
    }

    private void add(Segment s) {
        for (int z = Math.floorDiv(s.z + Math.min(0, s.dz) - REACH, 32);
             z <= Math.floorDiv(s.z + Math.max(0, s.dz) + REACH, 32); z++) {
            for (int x = Math.floorDiv(s.x + Math.min(0, s.dx) - REACH, 32);
                 x <= Math.floorDiv(s.x + Math.max(0, s.dx) + REACH, 32); x++) {
                buckets.computeIfAbsent(key(x, z), ignored -> new ArrayList<>()).add(s);
            }
        }
    }

    Profile profile(int x, int z) {
        var segments = buckets.get((z / 32) * side + x / 32);
        if (segments == null) return new Profile(0, REACH);
        double relief = 0, closest = REACH;
        for (var s : segments) {
            int u = topology.delta(s.x, x), v = topology.delta(s.z, z);
            double t = Math.max(0, Math.min(1, (u * s.dx + v * s.dz) / (double) (s.dx * s.dx + s.dz * s.dz)));
            double run = Math.hypot(u - t * s.dx, v - t * s.dz);
            closest = Math.min(closest, run);
            if (run >= REACH) continue;
            // Sharper at the crest, less steep toward the flanks. Envelope of continuous
            // faces: changing the winning segment cannot open a discontinuous trench.
            double fall = 1.8 * Math.min(12, run) + TectonicMountains.FACE * Math.max(0, run - 12);
            double blend = Math.min(1, (REACH - run) / 16);
            relief = Math.max(relief, (s.a + t * (s.b - s.a) - fall) * blend);
        }
        return new Profile(relief, closest);
    }

    private int neighbor(int i, int d) { return key(i % side + X[d], i / side + Z[d]); }
    private int key(int x, int z) { return Math.floorMod(z, side) * side + Math.floorMod(x, side); }
}
