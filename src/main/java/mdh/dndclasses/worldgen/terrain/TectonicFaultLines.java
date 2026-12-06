package mdh.dndclasses.worldgen.terrain;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Separates regional extension basins from narrow chasms on local fractures. */
final class TectonicFaultLines {
    private static final int CELL = 32;
    private static final int JOINT_SPACING = 128;
    private final Map<Integer, List<Triangle>> buckets = new HashMap<>();
    private final Map<Integer, List<Graben>> grabens = new HashMap<>();
    private static final int RIFT_BUCKET = 256;
    private static final int RIFT_REACH = 224;
    private final int side, period;
    private record Point(double x, double z) {
        Point offset(double dx, double dz) { return new Point(x + dx, z + dz); }
        double distance(Point other) { return Math.hypot(other.x - x, other.z - z); }
    }
    private record Cut(Point center, Point left, Point right, double tip) {}
    private record Triangle(Point a, double ux, double uz, double vx, double vz,
                            double inverseArea, double edgeA, double edgeB, double edgeC,
                            double tipA, double tipB, double tipC) {}
    record View(int x, int z, int size) {}
    record Rift(double strength, double depth, int axisX, int axisZ, double nx, double nz) {
        static final Rift NONE = new Rift(0, 0, 0, 0, 0, 0);
    }
    private record Graben(Point start, double dx, double dz, double length,
                          double along, double total, int salt, boolean closed) {}
    private View longest;
    private View longestRift;
    private double longestLength;
    private double longestRiftLength;

    View view() { return longest; }
    View riftView() { return longestRift; }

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
                    trace(path, loops && b == path.get(0));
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

    private void trace(List<Integer> path, boolean closed) {
        if (path.size() < 4) return;
        int n = path.size();
        Point[] raw = new Point[n];
        for (int i = 0; i < n; i++) {
            int p = path.get(i), u = p % side * CELL, v = p / side * CELL;
            raw[i] = i == 0 ? new Point(u, v)
                    : raw[i - 1].offset(delta(raw[i - 1].x, u), delta(raw[i - 1].z, v));
        }
        Point[] guide = raw.clone();
        double[] stations = new double[n];
        for (int i = 1; i < n - 1; i++) {
            guide[i] = new Point((raw[i - 1].x + 2 * raw[i].x + raw[i + 1].x) / 4,
                    (raw[i - 1].z + 2 * raw[i].z + raw[i + 1].z) / 4);
        }
        for (int i = 1; i < n; i++) stations[i] = stations[i - 1] + guide[i].distance(guide[i - 1]);
        double total = stations[n - 1];
        if (total < 88) return;
        if (total >= 720) {
            basin(guide, stations, total, path.get(0), closed);
            return;
        }
        var knots = new ArrayList<Point>();
        knots.add(guide[0]);
        int salt = path.get(0) * 31 + path.get(n - 1);
        double spacing = Math.min(JOINT_SPACING, total / (closed ? 5 : 2.8));
        double at = spacing * (0.6 + 0.28 * joint(salt));
        for (int i = 1, edge = 1; at < total - spacing * 0.40; i++) {
            while (stations[edge] <= at) edge++;
            Point a = guide[edge - 1], b = guide[edge];
            double t = (at - stations[edge - 1]) / (stations[edge] - stations[edge - 1]);
            Point before = guide[Math.max(0, edge - 2)], after = guide[Math.min(n - 1, edge + 1)];
            double run = before.distance(after);
            double turn = Math.min(13, spacing * 0.13) * joint(salt + i * 7);
            Point point = new Point(mix(a.x, b.x, t), mix(a.z, b.z, t));
            knots.add(run < 1 ? point : point.offset((before.z - after.z) * turn / run, (after.x - before.x) * turn / run));
            at += spacing * (1 + 0.50 * joint(salt + i * 11));
        }
        knots.add(guide[n - 1]);
        // Bevel the sharpest bends without turning the fracture into a meandering river.
        for (int i = knots.size() - 2; i > 0; i--) {
            Point a = knots.get(i - 1), b = knots.get(i), c = knots.get(i + 1);
            double incoming = a.distance(b), outgoing = b.distance(c);
            if (incoming < 1 || outgoing < 1) continue;
            double cosine = ((b.x - a.x) * (c.x - b.x) + (b.z - a.z) * (c.z - b.z)) / (incoming * outgoing);
            if (cosine >= 0.68) continue;
            double run = Math.min(28, 0.27 * Math.min(incoming, outgoing));
            knots.set(i, new Point(mix(b.x, a.x, run / incoming), mix(b.z, a.z, run / incoming)));
            knots.add(i + 1, new Point(mix(b.x, c.x, run / outgoing), mix(b.z, c.z, run / outgoing)));
        }
        Point[] center = knots.toArray(Point[]::new);
        int pieces = center.length - 1;

        double[] lengths = new double[pieces + 1];
        for (int i = 1; i <= pieces; i++) lengths[i] = lengths[i - 1] + center[i].distance(center[i - 1]);
        double carvedLength = lengths[pieces];
        Cut previous = null, first = null;
        for (int i = 0; i <= pieces; i++) {
            Point p = center[i];
            Cut cut;
            if (closed && i == pieces) {
                cut = new Cut(p, first.left.offset(p.x - first.center.x, p.z - first.center.z),
                        first.right.offset(p.x - first.center.x, p.z - first.center.z), 1);
            } else {
                Point before = i > 0 ? center[i - 1] : closed
                        ? center[pieces - 1].offset(p.x - center[pieces].x, p.z - center[pieces].z) : p;
                Point after = i < pieces ? center[i + 1] : p;
                double tip = closed ? 1 : Math.min(1, Math.min(lengths[i], carvedLength - lengths[i]) / 28);
                cut = crossSection(p, before, after, tip, salt + i * 19);
            }
            if (i == 0) first = cut;
            if (previous != null) {
                wall(previous, cut, previous.left, cut.left);
                wall(previous, cut, previous.right, cut.right);
            }
            previous = cut;
        }

        if (carvedLength > longestLength) {
            longestLength = carvedLength;
            double minX = center[0].x, maxX = minX, minZ = center[0].z, maxZ = minZ;
            for (Point p : center) {
                minX = Math.min(minX, p.x); maxX = Math.max(maxX, p.x);
                minZ = Math.min(minZ, p.z); maxZ = Math.max(maxZ, p.z);
            }
            longest = new View((int) Math.round((minX + maxX) / 2), (int) Math.round((minZ + maxZ) / 2),
                    (int) Math.ceil(Math.max(maxX - minX, maxZ - minZ)) + 100);
        }
    }

    private void basin(Point[] guide, double[] stations, double total, int salt, boolean closed) {
        // Remove the 32-block stair pattern before building the much wider basin.
        Point[] axis = guide.clone();
        for (int i = 1; i < axis.length - 1; i++) {
            double x = 0, z = 0;
            int radius = Math.min(4, Math.min(i, axis.length - 1 - i));
            for (int j = -radius; j <= radius; j++) {
                int w = radius + 1 - Math.abs(j);
                x += w * guide[i + j].x;
                z += w * guide[i + j].z;
            }
            double count = (radius + 1) * (radius + 1);
            axis[i] = new Point(x / count, z / count);
        }
        for (int i = 1; i < axis.length; i++) {
            Point a = axis[i - 1], b = axis[i];
            double length = a.distance(b);
            if (length < 1) continue;
            var face = new Graben(a, b.x - a.x, b.z - a.z, length, stations[i - 1], total, salt, closed);
            for (int z = riftBucket(Math.min(a.z, b.z) - RIFT_REACH); z <= riftBucket(Math.max(a.z, b.z) + RIFT_REACH); z++) {
                for (int x = riftBucket(Math.min(a.x, b.x) - RIFT_REACH); x <= riftBucket(Math.max(a.x, b.x) + RIFT_REACH); x++) {
                    grabens.computeIfAbsent(riftKey(x, z), ignored -> new ArrayList<>()).add(face);
                }
            }
        }
        if (total > longestRiftLength) {
            longestRiftLength = total;
            double minX = axis[0].x, maxX = minX, minZ = axis[0].z, maxZ = minZ;
            for (Point p : axis) {
                minX = Math.min(minX, p.x); maxX = Math.max(maxX, p.x);
                minZ = Math.min(minZ, p.z); maxZ = Math.max(maxZ, p.z);
            }
            longestRift = new View((int) Math.round((minX + maxX) / 2), (int) Math.round((minZ + maxZ) / 2),
                    (int) Math.ceil(Math.max(maxX - minX, maxZ - minZ)) + 2 * RIFT_REACH);
        }
    }

    Rift rift(int x, int z) {
        return rift(x, z, false);
    }

    Rift rift(int x, int z, boolean legacy) {
        var nearby = grabens.get(riftKey(riftBucket(x), riftBucket(z)));
        if (nearby == null) return Rift.NONE;
        Graben best = null;
        double nearest = RIFT_REACH * RIFT_REACH, signed = 0, along = 0, projection = 0;
        for (var g : nearby) {
            double u = delta(g.start.x, x), v = delta(g.start.z, z);
            double t = unit((u * g.dx + v * g.dz) / (g.length * g.length));
            double ex = u - t * g.dx, ez = v - t * g.dz;
            double distance = ex * ex + ez * ez;
            if (distance >= nearest) continue;
            nearest = distance;
            best = g;
            projection = t;
            signed = Math.copySign(Math.sqrt(distance), g.dx * v - g.dz * u);
            along = g.along + t * g.length;
        }
        if (best == null) return Rift.NONE;
        if (!legacy) {
            // Blend complete cross sections, including their basin depth, where axis
            // segments compete. The closest axis alone is discontinuous at tight bends.
            double sum = 0, strength = 0, depth = 0, ax = 0, az = 0, nx = 0, nz = 0, active = 0;
            for (var g : nearby) {
                double u = delta(g.start.x, x), v = delta(g.start.z, z);
                double t = unit((u * g.dx + v * g.dz) / (g.length * g.length));
                double ex = u - t * g.dx, ez = v - t * g.dz;
                double squared = ex * ex + ez * ez;
                double distance = Math.sqrt(squared);
                if (distance >= RIFT_REACH) continue;
                double weight = ease((RIFT_REACH - distance) / 32) * g.length
                        * Math.exp((nearest - squared) / 4096);
                if (weight < 1e-10) continue;
                sum += weight;
                double lateral = (g.dx * v - g.dz * u) / g.length;
                Rift section = section(g, distance, lateral, g.along + t * g.length, t, false);
                double influence = weight * section.strength;
                if (influence == 0) continue;
                active += influence;
                strength += influence;
                depth += influence * section.depth;
                ax += influence * (x - ex);
                az += influence * (z - ez);
                nx += influence * section.nx;
                nz += influence * section.nz;
            }
            return active == 0 ? Rift.NONE : new Rift(strength / sum, depth / active,
                    (int) Math.round(ax / active), (int) Math.round(az / active), nx / active, nz / active);
        }
        return section(best, Math.abs(signed), signed, along, projection, true);
    }

    private static Rift section(Graben best, double distance, double signed, double along,
                                double projection, boolean legacy) {
        double station = along / 560;
        int band = (int) station;
        double skew = mix(joint(best.salt + band * 31), joint(best.salt + (band + 1) * 31), ease(station - band));
        double k = skew * (legacy ? Math.signum(signed) : Math.max(-1, Math.min(1, signed / 24)));
        double floor = 48 + 20 * k;
        double shoulder = 85 + 54 * k;
        double depth = 48 - 12 * skew * Math.max(-1, Math.min(1, signed / 48));
        if (!legacy) {
            // Irregularly spaced fault blocks have broad interiors and short transfer ramps.
            int block = (int) (along / 640);
            double start = block * 640 + 105 * joint(best.salt + block * 101 + 7);
            if (along < start) {
                block--;
                start = block * 640 + 105 * joint(best.salt + block * 101 + 7);
            }
            double end = (block + 1) * 640 + 105 * joint(best.salt + (block + 1) * 101 + 7);
            if (along >= end) {
                start = end;
                block++;
                end = (block + 1) * 640 + 105 * joint(best.salt + (block + 1) * 101 + 7);
            }
            double progress = unit((along - start) / (end - start));
            double transfer = ease(Math.min(progress, 1 - progress) / 0.27);
            double scale = 0.68 + 0.32 * joint(best.salt + block * 151 + 17);
            floor *= 0.35 + transfer * (0.55 + 0.65 * scale);
            shoulder *= 0.82 + 0.18 * transfer;
            double tilt = skew * Math.max(-1, Math.min(1, signed / Math.max(1, floor)));
            depth = (21 + transfer * (24 + 31 * scale)) * (1 - 0.29 * tilt);
        }
        double strength = ease(1 - (distance - floor) / shoulder);
        if (!best.closed) strength *= ease(Math.min(along, best.total - along) / 180);
        // A gently tilted floor is deepest next to the steeper border fault.
        return strength <= 0 ? Rift.NONE : new Rift(strength, depth,
                (int) Math.round(best.start.x + projection * best.dx),
                (int) Math.round(best.start.z + projection * best.dz), -best.dz / best.length, best.dx / best.length);
    }

    private int riftKey(int x, int z) {
        int size = (period + RIFT_BUCKET - 1) / RIFT_BUCKET;
        return Math.floorMod(z, size) * size + Math.floorMod(x, size);
    }

    private static int riftBucket(double position) { return (int) Math.floor(position / RIFT_BUCKET); }
    private static double unit(double value) { return Math.max(0, Math.min(1, value)); }
    private static double ease(double value) { double t = unit(value); return t * t * (3 - 2 * t); }

    private static Cut crossSection(Point p, Point before, Point after, double tip, int salt) {
        double incoming = p.distance(before), outgoing = p.distance(after);
        double ax = incoming < 1 ? 0 : (before.z - p.z) / incoming;
        double az = incoming < 1 ? 0 : (p.x - before.x) / incoming;
        double bx = outgoing < 1 ? ax : (p.z - after.z) / outgoing;
        double bz = outgoing < 1 ? az : (after.x - p.x) / outgoing;
        if (incoming < 1) { ax = bx; az = bz; }
        // Both segments meet at the angle bisector. Bound the miter for near reversals.
        double divisor = Math.max(0.85, 1 + ax * bx + az * bz);
        double nx = (ax + bx) / divisor, nz = (az + bz) / divisor;
        double limit = 0.46 * Math.min(incoming, outgoing);
        double left = Math.min(13 + 5 * joint(salt), limit);
        double right = Math.min(13 + 5 * joint(salt + 151), limit);
        return new Cut(p, p.offset(nx * left, nz * left), p.offset(-nx * right, -nz * right), tip);
    }

    private void wall(Cut a, Cut b, Point edgeA, Point edgeB) {
        // Give each wall a second offset inside the segment. Its angular profile
        // has separate widths on the two sides, while the floor runs through each joint.
        double phase = 0.30 + 0.17 * joint((int) (edgeA.x + 71 * edgeA.z + edgeB.x));
        Point center = new Point(mix(a.center.x, b.center.x, phase), mix(a.center.z, b.center.z, phase));
        double spread = 1 + 0.28 * joint((int) (edgeB.x - 53 * edgeB.z));
        Point edge = center.offset((mix(edgeA.x, edgeB.x, phase) - center.x) * spread,
                (mix(edgeA.z, edgeB.z, phase) - center.z) * spread);
        Cut middle = new Cut(center, edge, edge, mix(a.tip, b.tip, phase));
        wallStrip(a, middle, edgeA, edge);
        wallStrip(middle, b, edge, edgeB);
    }

    private void wallStrip(Cut a, Cut b, Point edgeA, Point edgeB) {
        add(a.center, b.center, edgeB, 0, 0, 1, a.tip, b.tip, b.tip);
        add(a.center, edgeB, edgeA, 0, 1, 1, a.tip, b.tip, a.tip);
    }

    private void add(Point a, Point b, Point c, double edgeA, double edgeB, double edgeC,
                     double tipA, double tipB, double tipC) {
        double ux = b.x - a.x, uz = b.z - a.z, vx = c.x - a.x, vz = c.z - a.z;
        double area = ux * vz - uz * vx;
        if (Math.abs(area) < 1e-6) return;
        var triangle = new Triangle(a, ux, uz, vx, vz, 1 / area, edgeA, edgeB, edgeC, tipA, tipB, tipC);
        for (int z = bucket(Math.min(a.z, Math.min(b.z, c.z)));
             z <= bucket(Math.max(a.z, Math.max(b.z, c.z))); z++) {
            for (int x = bucket(Math.min(a.x, Math.min(b.x, c.x)));
                 x <= bucket(Math.max(a.x, Math.max(b.x, c.x))); x++) {
                buckets.computeIfAbsent(key(x, z), ignored -> new ArrayList<>()).add(triangle);
            }
        }
    }

    double weight(int x, int z) {
        var nearby = buckets.get((z / CELL) * side + x / CELL);
        if (nearby == null) return 0;
        double best = 0;
        for (var s : nearby) {
            double xFromA = delta(s.a.x, x), zFromA = delta(s.a.z, z);
            double b = (xFromA * s.vz - zFromA * s.vx) * s.inverseArea;
            double c = (s.ux * zFromA - s.uz * xFromA) * s.inverseArea;
            double a = 1 - b - c;
            if (a < -1e-9 || b < -1e-9 || c < -1e-9) continue;
            double edge = a * s.edgeA + b * s.edgeB + c * s.edgeC;
            double tip = a * s.tipA + b * s.tipB + c * s.tipC;
            // Keep a narrow but rasterizable deep floor when the center cuts diagonally.
            double flank = unit((1 - edge) / 0.86);
            // Rock benches and rubble aprons vary along the fracture and by elevation.
            // Anchor the modulation at both ends to keep the rim and deep floor connected.
            double bedding = bedding(x, z);
            double middle = 0.43 + 0.16 * bedding;
            double bench = ease((flank - middle) / 0.24);
            double upper = ease(flank / 0.46);
            double profile = 0.52 * flank + 0.22 * ease(flank) + 0.16 * upper + 0.10 * bench;
            double depth = tip * profile;
            best = Math.max(best, Math.min(1, depth));
        }
        return best;
    }

    private double bedding(int x, int z) {
        int col = x / CELL, row = z / CELL;
        double u = ease((x % CELL) / (double) CELL), v = ease((z % CELL) / (double) CELL);
        return mix(mix(joint(key(col, row)), joint(key(col + 1, row)), u),
                mix(joint(key(col, row + 1)), joint(key(col + 1, row + 1)), u), v);
    }

    private static double joint(int n) {
        int h = (n ^ 0x796d3a) * 0x9e3779b9;
        return ((h ^ (h >>> 16)) >>> 24) / 127.5 - 1;
    }

    private static double mix(double a, double b, double t) { return a + (b - a) * t; }

    private double delta(double a, double b) {
        double difference = b - a;
        return difference - Math.floor(difference / period + 0.5) * period;
    }
    private static int bucket(double coordinate) { return (int) Math.floor(coordinate / CELL); }
    private int key(int x, int z) { return Math.floorMod(z, side) * side + Math.floorMod(x, side); }
}
