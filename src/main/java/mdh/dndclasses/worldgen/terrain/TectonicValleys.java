package mdh.dndclasses.worldgen.terrain;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Dry tributary valleys join the existing river network without changing its wet footprint. */
final class TectonicValleys {
    private static final int CELL = 32, BUCKET = 128, REACH = 112;
    private final WorldTopology topology;
    private final int bins;
    private final Map<Integer, List<Reach>> index = new HashMap<>();
    private final List<View> views = new ArrayList<>();

    record View(int x, int z, int headX, int headZ, double relief) {}
    private record Reach(double x, double z, double dx, double dz, double inverse,
                         double floor, double drop, double width, double widen, double weight, double gain) {}

    TectonicValleys(TectonicSnapshot map) {
        int side = map.gridSide(), size = side * side;
        topology = new WorldTopology(side * CELL, CELL);
        bins = topology.sideBlocks() / BUCKET;
        int[] next = new int[size], root = new int[size];
        byte[] length = new byte[size];
        Arrays.fill(next, -1);
        var queue = new ArrayDeque<Integer>();
        for (int i = 0; i < size; i++) {
            if (map.riverRadius(i) < 3 || map.oceanCell(i) || map.lakeCell(i)) continue;
            root[i] = next[i] = i;
            queue.add(i);
        }
        var heads = new ArrayList<Integer>();
        while (!queue.isEmpty()) {
            int i = queue.remove(), steps = length[i];
            if (steps == 24) continue;
            for (int d = 0; d < 8; d++) {
                int j = neighbor(i, TectonicSnapshot.riverDx(d), TectonicSnapshot.riverDz(d), side);
                if (next[j] >= 0 || map.riverRadius(j) > 0 || map.oceanCell(j) || map.lakeCell(j)) continue;
                float h = map.elevation(j);
                if (h < 18 || h < map.elevation(i) + 0.06 || h - map.elevation(root[i]) > 125) continue;
                // Follow the steepest descent on the tectonic surface, not straight spokes.
                double grade = 0;
                for (int k = 0; k < 8; k++) {
                    int dx = TectonicSnapshot.riverDx(k), dz = TectonicSnapshot.riverDz(k);
                    int n = neighbor(j, dx, dz, side);
                    double slope = (h - map.elevation(n)) / (dx == 0 || dz == 0 ? 1 : 1.41421356237);
                    grade = Math.max(slope, grade);
                }
                double joiningGrade = (h - map.elevation(i)) /
                        (TectonicSnapshot.riverDx(d) == 0 || TectonicSnapshot.riverDz(d) == 0 ? 1 : 1.41421356237);
                // Allow near-steepest routes to meet the cut river or follow a broad
                // slope without requiring alignment with the raw D8 cell chain.
                if (joiningGrade < grade * (steps == 0 ? 0.28 : 0.61)) continue;
                next[j] = i;
                root[j] = root[i];
                length[j] = (byte) (steps + 1);
                queue.add(j);
                if (steps >= 4 && h >= 31 && h - map.elevation(root[j]) >= 5) heads.add(j);
            }
        }
        heads.sort(Comparator.<Integer>comparingDouble(i ->
                length[i] * 1.9 + map.elevation(i) - map.elevation(root[i])).reversed());
        boolean[] used = new boolean[size];
        for (int head : heads) {
            boolean clear = true;
            for (int z = -4; z <= 4 && clear; z++) for (int x = -4; x <= 4; x++) {
                if (used[neighbor(head, x, z, side)]) { clear = false; break; }
            }
            if (!clear) continue;
            int count = length[head], end = root[head], cur = head;
            double[] x = new double[count + 1], z = new double[count + 1];
            x[0] = worldX(head, side);
            z[0] = worldZ(head, side);
            double mouth = map.sample(worldX(end, side), worldZ(end, side)).ground();
            for (int at = 1; at <= count; at++) {
                int j = next[cur];
                x[at] = x[at - 1] + topology.delta(worldX(cur, side), worldX(j, side));
                z[at] = z[at - 1] + topology.delta(worldZ(cur, side), worldZ(j, side));
                cur = j;
            }
            double relief = height(map, head) - mouth;
            if (relief < 10) continue;
            for (int j = head; j != end; j = next[j]) used[j] = true;
            views.add(new View(worldX(end, side), worldZ(end, side), (int) x[0], (int) z[0], relief));
            for (int at = 0; at < count; at++) {
                double ax = x[at], az = z[at], bx = x[at + 1], bz = z[at + 1];
                double mx = (ax + bx) * 0.5, mz = (az + bz) * 0.5;
                double floor = floor(at, mouth, relief, count), following = floor(at + 1, mouth, relief, count);
                double width = width(at, count, relief), followingWidth = width(at + 1, count, relief);
                double sx = at == 0 ? ax : (x[at - 1] + ax) * 0.5;
                double sz = at == 0 ? az : (z[at - 1] + az) * 0.5;
                double f0 = at == 0 ? floor : (floor(at - 1, mouth, relief, count) + floor) * 0.5;
                double w0 = at == 0 ? width : (width(at - 1, count, relief) + width) * 0.5;
                double w1 = (width + followingWidth) * 0.5, f1 = (floor + following) * 0.5;
                int n = at == 0 ? 2 : 4;
                double px = sx, pz = sz;
                for (int sub = 1; sub <= n; sub++) {
                    double t = (double) sub / n, u = 1 - t;
                    double qx = u * u * sx + 2 * u * t * ax + t * t * mx;
                    double qz = u * u * sz + 2 * u * t * az + t * t * mz;
                    double a = (double) (sub - 1) / n;
                    add(px, pz, qx, qz, mix(f0, f1, a), mix(f0, f1, t), mix(w0, w1, a), mix(w0, w1, t),
                            Math.min(1, (at - 0.5 + a) / 2), Math.min(1, (at - 0.5 + t) / 2));
                    px = qx;
                    pz = qz;
                }
                if (at + 1 == count) add(mx, mz, bx, bz, f1, following, w1, followingWidth, 1, 1);
            }
        }
    }

    List<View> views() { return views; }

    double cut(int x, int z, double ground) {
        var nearby = index.get(key(x / BUCKET, z / BUCKET));
        if (nearby == null) return 0;
        double cut = 0;
        for (var r : nearby) {
            double u = delta(r.x, x), v = delta(r.z, z);
            double t = clamp((u * r.dx + v * r.dz) * r.inverse);
            double a = u - t * r.dx, b = v - t * r.dz, width = r.width + t * r.widen;
            double normalized = (a * a + b * b) / (width * width);
            if (normalized >= 1) continue;
            double cross = Math.sqrt(normalized);
            double floor = r.floor + t * r.drop + 4 * cross;
            double weight = Math.max(0, r.weight + t * r.gain);
            cut = Math.max(cut, Math.max(0, ground - floor) * ease(1 - cross) * ease(weight));
        }
        return cut;
    }

    private void add(double x, double z, double endX, double endZ, double floor, double endFloor,
                     double width, double endWidth, double weight, double endWeight) {
        double dx = endX - x, dz = endZ - z, squared = dx * dx + dz * dz;
        if (squared < 0.01) return;
        var reach = new Reach(x, z, dx, dz, 1 / squared, floor, endFloor - floor, width, endWidth - width,
                weight, endWeight - weight);
        double radius = Math.min(REACH, Math.max(width, endWidth));
        for (int bz = bucket(Math.min(z, endZ) - radius); bz <= bucket(Math.max(z, endZ) + radius); bz++) {
            for (int bx = bucket(Math.min(x, endX) - radius); bx <= bucket(Math.max(x, endX) + radius); bx++) {
                index.computeIfAbsent(key(bx, bz), unused -> new ArrayList<>()).add(reach);
            }
        }
    }

    private static double floor(int at, double mouth, double relief, int count) {
        double u = (double) at / count;
        return mix(mouth + 2, mouth + relief - Math.min(22, relief * 0.28), Math.pow(1 - u, 1.45));
    }
    private static double width(int at, int count, double relief) {
        return 23 + Math.min(47, relief * 0.62) * ease((double) at / count);
    }
    private double delta(double a, int b) {
        int whole = (int) Math.floor(a);
        return topology.delta(whole, b) - (a - whole);
    }
    private int key(int x, int z) { return Math.floorMod(z, bins) * bins + Math.floorMod(x, bins); }
    private static int bucket(double x) { return (int) Math.floor(x / BUCKET); }
    private static int worldX(int i, int side) { return i % side * CELL + 16; }
    private static int worldZ(int i, int side) { return i / side * CELL + 16; }
    private static double height(TectonicSnapshot map, int i) { return TectonicSnapshot.SEA + map.elevation(i); }
    private static int neighbor(int i, int x, int z, int side) {
        return Math.floorMod(i / side + z, side) * side + Math.floorMod(i % side + x, side);
    }
    private static double mix(double a, double b, double t) { return a + (b - a) * t; }
    private static double clamp(double a) { return Math.max(0, Math.min(1, a)); }
    private static double ease(double t) { return t * t * (3 - 2 * t); }
}
