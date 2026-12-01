package mdh.dndclasses.worldgen.terrain;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;

/** A sparse index of the original fault edges and short links across raster gaps. */
final class TectonicFaultLines {
    private static final int CELL = 32;
    private static final int WIDTH = 24;
    private final Map<Integer, List<Segment>> buckets = new HashMap<>();
    private final int side, period;
    private record Segment(int x, int z, int dx, int dz, double start, double length, double total) {}
    record View(int x, int z, int size) {}
    private View longest;
    private double longestLength;

    View view() { return longest; }

    TectonicFaultLines(byte[] faults, int side) {
        this.side = side;
        period = side * CELL;
        var ends = new HashMap<Integer, Integer>();
        var graph = new java.util.TreeMap<Integer, List<Integer>>();
        for (int i = 0; i < faults.length; i++) {
            if ((faults[i] & 1) != 0) edge(graph, ends, (i % side + 1) * CELL, i / side * CELL, 0, CELL);
            if ((faults[i] & 2) != 0) edge(graph, ends, i % side * CELL, (i / side + 1) * CELL, CELL, 0);
        }
        // Degree-one endpoints only. Mutual matches avoid chains of parallel spurs.
        var next = new HashMap<Integer, Integer>();
        for (var end : ends.entrySet()) {
            int i = end.getKey(), dir = end.getValue();
            if (dir < 0) continue;
            int x = i % side, z = i / side, best = -1;
            double score = 0;
            for (int dz = -3; dz <= 3; dz++) for (int dx = -3; dx <= 3; dx++) {
                int norm = dx * dx + dz * dz;
                if (norm == 0 || norm > 10) continue;
                int j = key(x + dx, z + dz), other = ends.getOrDefault(j, -1);
                if (other < 0) continue;
                int forward = dot(dir, dx, dz), back = dot(other, -dx, -dz);
                // A raster stair can put the two tips on the same cross-section,
                // or one cell past one another. Opposite tips may bridge that offset.
                boolean stair = ((dir + 2) & 3) == other && norm <= 5
                        && Math.abs(forward) <= 1 && (dir % 2 == 0 ? dz != 0 : dx != 0);
                if (!stair && (forward <= 0 || back <= 0)) continue;
                double rank = (3.0 + forward + back) / (norm * norm);
                if (rank > score || rank == score && j < best) { score = rank; best = j; }
            }
            if (best >= 0) next.put(i, best);
        }
        for (var link : next.entrySet()) {
            int a = link.getKey(), b = link.getValue();
            if (a < b && next.getOrDefault(b, -1) == a) {
                connect(graph, a, b);
            }
        }
        Set<Long> used = new HashSet<>();
        for (boolean loops : new boolean[]{false, true}) {
            for (var node : graph.entrySet()) {
                if (!loops && node.getValue().size() == 2) continue;
                for (int n : node.getValue()) {
                    int a = node.getKey(), b = n;
                    if (!used.add(edgeId(a, b))) continue;
                    var path = new ArrayList<Integer>();
                    path.add(a);
                    while (true) {
                        path.add(b);
                        var adjacent = graph.get(b);
                        if (adjacent.size() != 2) break;
                        int c = adjacent.get(0) == a ? adjacent.get(1) : adjacent.get(0);
                        if (!used.add(edgeId(b, c))) break;
                        a = b;
                        b = c;
                    }
                    trace(path);
                }
            }
        }
    }

    private static int dot(int direction, int x, int z) {
        return switch (direction) { case 0 -> x; case 1 -> z; case 2 -> -x; default -> -z; };
    }

    private void edge(Map<Integer, List<Integer>> graph, Map<Integer, Integer> ends, int x, int z, int dx, int dz) {
        int direction = dx != 0 ? 0 : 1;
        int a = key(x / CELL, z / CELL), b = key((x + dx) / CELL, (z + dz) / CELL);
        ends.merge(a, direction + 2, (u, v) -> -1);
        ends.merge(b, direction, (u, v) -> -1);
        connect(graph, a, b);
    }

    private static void connect(Map<Integer, List<Integer>> graph, int a, int b) {
        var edges = graph.computeIfAbsent(a, ignored -> new ArrayList<>());
        if (edges.contains(b)) return;
        edges.add(b);
        graph.computeIfAbsent(b, ignored -> new ArrayList<>()).add(a);
    }

    private static long edgeId(int a, int b) {
        return ((long) Math.min(a, b) << 32) | Math.max(a, b);
    }

    private void trace(List<Integer> path) {
        if (path.size() < 4) return;
        int n = path.size();
        int[] x = new int[n], z = new int[n];
        for (int i = 0; i < n; i++) {
            int p = path.get(i), u = p % side * CELL, v = p / side * CELL;
            x[i] = i == 0 ? u : x[i - 1] + delta(x[i - 1], u);
            z[i] = i == 0 ? v : z[i - 1] + delta(z[i - 1], v);
        }
        // Chaikin corner cuts collapse grid stairs into diagonal segments while retaining
        // the original endpoints. The carved centerline remains a polyline.
        int[] u = new int[2 * n], v = new int[2 * n];
        u[0] = x[0]; v[0] = z[0];
        for (int i = 0; i < n - 1; i++) {
            u[2 * i + 1] = (3 * x[i] + x[i + 1]) / 4; v[2 * i + 1] = (3 * z[i] + z[i + 1]) / 4;
            u[2 * i + 2] = (x[i] + 3 * x[i + 1]) / 4; v[2 * i + 2] = (z[i] + 3 * z[i + 1]) / 4;
        }
        u[2 * n - 1] = x[n - 1]; v[2 * n - 1] = z[n - 1];
        double total = 0;
        for (int i = 1; i < u.length; i++) total += Math.hypot(u[i] - u[i - 1], v[i] - v[i - 1]);
        if (total < 88) return;
        double at = 0;
        for (int i = 1; i < u.length; i++) {
            int dx = u[i] - u[i - 1], dz = v[i] - v[i - 1];
            double length = Math.hypot(dx, dz);
            if (length == 0) continue;
            add(new Segment(Math.floorMod(u[i - 1], period), Math.floorMod(v[i - 1], period), dx, dz, at, length, total));
            at += length;
        }
        if (total > longestLength) {
            longestLength = total;
            int minX = java.util.Arrays.stream(u).min().orElseThrow(), maxX = java.util.Arrays.stream(u).max().orElseThrow();
            int minZ = java.util.Arrays.stream(v).min().orElseThrow(), maxZ = java.util.Arrays.stream(v).max().orElseThrow();
            longest = new View((minX + maxX) / 2, (minZ + maxZ) / 2,
                    Math.max(maxX - minX, maxZ - minZ) + 80);
        }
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
        double best = 0;
        for (var s : nearby) {
            int u = delta(s.x, x), v = delta(s.z, z);
            double t = Math.max(0, Math.min(1, (u * s.dx + v * s.dz) / (double) (s.dx * s.dx + s.dz * s.dz)));
            double a = u - t * s.dx, b = v - t * s.dz;
            double along = s.start + t * s.length;
            double tip = Math.max(0, Math.min(1, Math.min(along, s.total - along) / 30));
            int band = (int) (along / 37);
            double phase = along / 37 - band;
            double width = 18 + mix(joint(band), joint(band + 1), phase * phase * (3 - 2 * phase)) * 5;
            width *= 0.35 + 0.65 * tip;
            double edge = Math.sqrt(a * a + b * b);
            double flank = Math.max(0, Math.min(1, (width - edge) / Math.max(2, width - 4)));
            // Small ribs interrupt the walls, without placing isolated columns in the floor.
            if (flank < 1) flank *= 1 - 0.32 * Math.max(0, joint((int) (along / 11)))
                    * Math.min(flank, 1 - flank);
            // Expose steep irregular walls and leave a narrow continuous floor.
            best = Math.max(best, tip * Math.pow(flank, 0.72));
        }
        return best;
    }

    private static double joint(int n) {
        int h = (n ^ 0x796d3a) * 0x9e3779b9;
        return ((h ^ (h >>> 16)) >>> 24) / 127.5 - 1;
    }

    private static double mix(double a, double b, double t) { return a + (b - a) * t; }

    private int delta(int a, int b) { return Math.floorMod(b - a + period / 2, period) - period / 2; }
    private int key(int x, int z) { return Math.floorMod(z, side) * side + Math.floorMod(x, side); }
}
