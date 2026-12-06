package mdh.dndclasses.worldgen.terrain;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** Thins the whole mountain footprint once, rather than finding a new crest in each column. */
final class TectonicRidgeLines {
    private static final int[] X = {0, 1, 1, 1, 0, -1, -1, -1};
    private static final int[] Z = {-1, -1, 0, 1, 1, 1, 0, -1};
    private static final int REACH = 192;
    private final Map<Integer, List<Segment>> buckets = new HashMap<>();
    private final int side;
    private final WorldTopology topology;
    private final TectonicSnapshot map;

    record Profile(double relief, double distance) {}
    private record Point(double x, double z, double height) {}
    private record Segment(double x, double z, double dx, double dz, double a, double b,
                           double inverseLengthSquared, double peakA, double peakB, double skew) {}

    TectonicRidgeLines(short[] distance, int side, TectonicSnapshot map) {
        this.map = map;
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
        var graph = new HashMap<Integer, List<Integer>>();
        for (int at = 0; at < count; at++) {
            int i = cells[at];
            for (int d = 2; d <= 5; d++) {
                int j = neighbor(i, d);
                if (!line[j] || j == i) continue;
                // Drop the diagonal when both cells already share an orthogonal route.
                if ((d & 1) != 0 && (line[neighbor(i, d - 1)] || line[neighbor(i, d + 1)])) continue;
                graph.computeIfAbsent(i, ignored -> new ArrayList<>(3)).add(j);
                graph.computeIfAbsent(j, ignored -> new ArrayList<>(3)).add(i);
            }
        }
        var used = new HashSet<Long>();
        for (boolean loops : new boolean[]{false, true}) {
            for (int at = 0; at < count; at++) {
                int start = cells[at];
                var adjacent = graph.get(start);
                if (adjacent == null || (!loops && adjacent.size() == 2)) continue;
                for (int next : adjacent) {
                    int prev = start, here = next;
                    if (!used.add(edgeId(prev, here))) continue;
                    var path = new ArrayList<Integer>();
                    path.add(start);
                    while (true) {
                        path.add(here);
                        var links = graph.get(here);
                        if (links.size() != 2) break;
                        int onward = links.get(0) == prev ? links.get(1) : links.get(0);
                        if (!used.add(edgeId(here, onward))) break;
                        prev = here;
                        here = onward;
                    }
                    trace(path, distance, loops && here == start,
                            adjacent.size() == 1, graph.get(here).size() == 1);
                }
            }
        }
    }

    private static long edgeId(int a, int b) {
        return ((long) Math.min(a, b) << 32) | Math.max(a, b);
    }

    private void trace(List<Integer> path, short[] distance, boolean closed, boolean firstTip, boolean lastTip) {
        int last = path.size() - 1;
        var raw = new Point[last + 1];
        for (int i = 0; i <= last; i++) {
            int cell = path.get(i);
            int x = cell % side * 32 + 16, z = cell / side * 32 + 16;
            Point prev = i == 0 ? null : raw[i - 1];
            raw[i] = new Point(i == 0 ? x : prev.x + topology.delta((int) prev.x, x),
                    i == 0 ? z : prev.z + topology.delta((int) prev.z, z), height(distance[cell]));
        }
        var controls = raw.clone();
        // Average across several cells to remove grid stairs. Keep junctions fixed so
        // that all branches meet at the same position and height.
        for (int i = closed ? 0 : 1; i < last; i++) {
            int radius = closed ? Math.min(3, (last - 1) / 2) : Math.min(3, Math.min(i, last - i));
            double x = 0, z = 0, h = 0;
            for (int j = -radius; j <= radius; j++) {
                Point p = pathPoint(raw, i + j, closed);
                int w = radius + 1 - Math.abs(j);
                x += w * p.x; z += w * p.z; h += w * p.height;
            }
            double sum = (radius + 1) * (radius + 1);
            controls[i] = new Point(x / sum, z / sum, h / sum);
        }
        if (closed) {
            controls[last] = new Point(controls[0].x + raw[last].x - raw[0].x,
                    controls[0].z + raw[last].z - raw[0].z, controls[0].height);
        }
        // Use the tectonic uplift along the skeleton to distinguish summits from passes.
        // Keep shared junctions consistent and bring free ends down into the shoulder.
        double[] peaks = new double[controls.length];
        for (int i = 0; i <= last; i++) {
            Point p = controls[i];
            double uplift = map.continuousGround((int) Math.round(p.x), (int) Math.round(p.z));
            double focus = Math.max(0, Math.min(1, (uplift - 164) / 80));
            double rise = 0.60 + 0.51 * focus;
            double taper = 1;
            if (firstTip) taper *= ease(Math.min(1, i / 3.0));
            if (lastTip) taper *= ease(Math.min(1, (last - i) / 3.0));
            peaks[i] = Math.min(TectonicMountains.MAX_RELIEF, p.height * rise * (0.18 + 0.82 * taper));
        }
        if (closed) peaks[last] = peaks[0];
        for (int i = 0; i < last; i++) {
            Point a = controls[i], b = controls[i + 1];
            Point before = pathPoint(controls, i - 1, closed), after = pathPoint(controls, i + 2, closed);
            double scaleA = !closed && i == 0 ? 1 : 0.5;
            double scaleB = !closed && i + 1 == last ? 1 : 0.5;
            int pieces = Math.max(2, (int) Math.ceil(Math.hypot(b.x - a.x, b.z - a.z) / 9));
            Point previous = a;
            for (int j = 1; j <= pieces; j++) {
                double t = (double) j / pieces;
                Point point = new Point(cubic(a.x, b.x, (b.x - before.x) * scaleA, (after.x - a.x) * scaleB, t),
                        cubic(a.z, b.z, (b.z - before.z) * scaleA, (after.z - a.z) * scaleB, t),
                        cubic(a.height, b.height, (b.height - before.height) * scaleA,
                                (after.height - a.height) * scaleB, t));
                double dx = point.x - previous.x, dz = point.z - previous.z;
                double lengthSquared = dx * dx + dz * dz;
                if (lengthSquared > 1e-6) {
                    double nx = -dz / Math.sqrt(lengthSquared), nz = dx / Math.sqrt(lengthSquared);
                    double mx = (previous.x + point.x) * 0.5, mz = (previous.z + point.z) * 0.5;
                    double left = map.continuousGround((int) Math.round(mx + 88 * nx), (int) Math.round(mz + 88 * nz));
                    double right = map.continuousGround((int) Math.round(mx - 88 * nx), (int) Math.round(mz - 88 * nz));
                    double skew = Math.max(-0.38, Math.min(0.38, (left - right) / 95));
                    double lastT = (double) (j - 1) / pieces;
                    add(new Segment(previous.x, previous.z, dx, dz, previous.height, point.height, 1 / lengthSquared,
                            mix(peaks[i], peaks[i + 1], ease(lastT)), mix(peaks[i], peaks[i + 1], ease(t)), skew));
                }
                previous = point;
            }
        }
    }

    private static Point pathPoint(Point[] path, int i, boolean closed) {
        int last = path.length - 1;
        if (!closed) return path[Math.max(0, Math.min(last, i))];
        Point point = path[Math.floorMod(i, last)];
        int lap = Math.floorDiv(i, last);
        return lap == 0 ? point : new Point(point.x + lap * (path[last].x - path[0].x),
                point.z + lap * (path[last].z - path[0].z), point.height);
    }

    private static double cubic(double a, double b, double da, double db, double t) {
        return a + t * (da + t * (3 * (b - a) - 2 * da - db + t * (2 * (a - b) + da + db)));
    }

    private static double mix(double a, double b, double t) { return a + (b - a) * t; }
    private static double ease(double t) { return t * t * (3 - 2 * t); }

    private static double height(short radius) {
        return TectonicMountains.MAX_RELIEF * Math.tanh(
                TectonicMountains.FACE * Math.max(0, radius * 3.2 - 16) / TectonicMountains.MAX_RELIEF);
    }

    private void add(Segment s) {
        for (int z = bucket(s.z + Math.min(0, s.dz) - REACH);
             z <= bucket(s.z + Math.max(0, s.dz) + REACH); z++) {
            for (int x = bucket(s.x + Math.min(0, s.dx) - REACH);
                 x <= bucket(s.x + Math.max(0, s.dx) + REACH); x++) {
                buckets.computeIfAbsent(key(x, z), ignored -> new ArrayList<>()).add(s);
            }
        }
    }

    Profile profile(int x, int z) {
        return profile(x, z, false);
    }

    Profile profile(int x, int z, boolean legacy) {
        var segments = buckets.get((z / 32) * side + x / 32);
        if (segments == null) return new Profile(0, REACH);
        double relief = 0, closest = REACH;
        for (var s : segments) {
            double u = delta(s.x, x), v = delta(s.z, z);
            double t = Math.max(0, Math.min(1, (u * s.dx + v * s.dz) * s.inverseLengthSquared));
            double dx = u - t * s.dx, dz = v - t * s.dz;
            double squared = dx * dx + dz * dz;
            if (squared >= REACH * REACH) continue;
            double run = Math.sqrt(squared);
            closest = Math.min(closest, run);
            double peak = legacy ? mix(s.a, s.b, t) : mix(s.peakA, s.peakB, t);
            double width = 20 + peak / TectonicMountains.FACE;
            if (!legacy) {
                double signed = (s.dx * v - s.dz * u) * Math.sqrt(s.inverseLengthSquared);
                width *= 1 + s.skew * Math.max(-1, Math.min(1, signed / 20));
            }
            double across = run / width;
            if (across < 1) {
                // Pointed crest, with the same face easing continuously into the foot.
                double foot = 1 - across;
                relief = Math.max(relief, peak * foot * foot * (1 + across));
            }
        }
        return new Profile(relief, closest);
    }

    private double delta(double a, int b) {
        int base = (int) Math.floor(a);
        return topology.delta(base, b) - (a - base);
    }

    private static int bucket(double coordinate) { return (int) Math.floor(coordinate / 32); }

    private int neighbor(int i, int d) { return key(i % side + X[d], i / side + Z[d]); }
    private int key(int x, int z) { return Math.floorMod(z, side) * side + Math.floorMod(x, side); }
}
