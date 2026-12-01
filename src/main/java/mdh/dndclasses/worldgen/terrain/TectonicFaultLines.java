package mdh.dndclasses.worldgen.terrain;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** A sparse index of the original fault edges and short links across raster gaps. */
final class TectonicFaultLines {
    private static final int CELL = 32;
    private static final int WIDTH = 18;
    private final Map<Integer, List<Segment>> buckets = new HashMap<>();
    private final int side, period;
    private record Segment(int x, int z, int dx, int dz) {}

    TectonicFaultLines(byte[] faults, int side) {
        this.side = side;
        period = side * CELL;
        var ends = new HashMap<Integer, Integer>();
        for (int i = 0; i < faults.length; i++) {
            if ((faults[i] & 1) != 0) edge(ends, (i % side + 1) * CELL, i / side * CELL, 0, CELL);
            if ((faults[i] & 2) != 0) edge(ends, i % side * CELL, (i / side + 1) * CELL, CELL, 0);
        }
        // Degree-one endpoints only. Mutual matches avoid chains of parallel spurs.
        var next = new HashMap<Integer, Integer>();
        for (var end : ends.entrySet()) {
            int i = end.getKey(), dir = end.getValue();
            if (dir < 0) continue;
            int x = i % side, z = i / side, best = -1;
            double score = 0;
            for (int dz = -2; dz <= 2; dz++) for (int dx = -2; dx <= 2; dx++) {
                int norm = dx * dx + dz * dz;
                if (norm == 0 || norm > 5) continue;
                int j = key(x + dx, z + dz), other = ends.getOrDefault(j, -1);
                if (other < 0) continue;
                int forward = dot(dir, dx, dz), back = dot(other, -dx, -dz);
                // A raster stair can put the two tips on the same cross-section,
                // or one cell past one another. Opposite tips may bridge that offset.
                boolean stair = ((dir + 2) & 3) == other && norm <= 2
                        && (dir % 2 == 0 ? dz != 0 : dx != 0);
                if (!stair && (forward <= 0 || back <= 0)) continue;
                double rank = (3.0 + forward + back) / (norm * norm);
                if (rank > score || rank == score && j < best) { score = rank; best = j; }
            }
            if (best >= 0) next.put(i, best);
        }
        for (var link : next.entrySet()) {
            int a = link.getKey(), b = link.getValue();
            if (a < b && next.getOrDefault(b, -1) == a) {
                add(new Segment(a % side * CELL, a / side * CELL,
                        delta(a % side * CELL, b % side * CELL), delta(a / side * CELL, b / side * CELL)));
            }
        }
    }

    private static int dot(int direction, int x, int z) {
        return switch (direction) { case 0 -> x; case 1 -> z; case 2 -> -x; default -> -z; };
    }

    private void edge(Map<Integer, Integer> ends, int x, int z, int dx, int dz) {
        int direction = dx != 0 ? 0 : 1;
        ends.merge(key(x / CELL, z / CELL), direction + 2, (a, b) -> -1);
        ends.merge(key((x + dx) / CELL, (z + dz) / CELL), direction, (a, b) -> -1);
        add(new Segment(Math.floorMod(x, period), Math.floorMod(z, period), dx, dz));
    }

    private void add(Segment s) {
        for (int z = Math.floorDiv(s.z + Math.min(0, s.dz) - WIDTH, CELL);
             z <= Math.floorDiv(s.z + Math.max(0, s.dz) + WIDTH, CELL); z++) {
            for (int x = Math.floorDiv(s.x + Math.min(0, s.dx) - WIDTH, CELL);
                 x <= Math.floorDiv(s.x + Math.max(0, s.dx) + WIDTH, CELL); x++) {
                buckets.computeIfAbsent(key(x, z), ignored -> new ArrayList<>()).add(s);
            }
        }
    }

    double weight(int x, int z) {
        var nearby = buckets.get((z / CELL) * side + x / CELL);
        if (nearby == null) return 0;
        double closest = WIDTH * WIDTH;
        for (var s : nearby) {
            int u = delta(s.x, x), v = delta(s.z, z);
            double t = Math.max(0, Math.min(1, (u * s.dx + v * s.dz) / (double) (s.dx * s.dx + s.dz * s.dz)));
            double a = u - t * s.dx, b = v - t * s.dz;
            closest = Math.min(closest, a * a + b * b);
        }
        double t = Math.min(1, (WIDTH - Math.sqrt(closest)) / 15);
        return t * t * (3 - 2 * t);
    }

    private int delta(int a, int b) { return Math.floorMod(b - a + period / 2, period) - period / 2; }
    private int key(int x, int z) { return Math.floorMod(z, side) * side + Math.floorMod(x, side); }
}
