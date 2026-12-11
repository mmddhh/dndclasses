package mdh.dndclasses.worldgen.terrain;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Dev survey of walkable winter crossings to a sea coast, using the save's actual snapshot. */
public final class CoastalRouteSurvey {
    private static final int STEP = 32;
    private static final WorldTopology WORLD = WorldTopology.standard();

    public static void main(String[] args) throws Exception {
        long seed = Long.parseLong(args[0]);
        var snapshotFile = Path.of(args[1]);
        TectonicSnapshot snapshot;
        try (var in = Files.newInputStream(snapshotFile)) {
            snapshot = TectonicSnapshot.read(in);
        }
        var survey = new CoastalRouteSurvey(snapshot, new TerrainColumns(seed, snapshot));
        if (args.length == 3 && args[2].equals("compare")) {
            survey.compare(new CoastalRouteSurvey(snapshot, new TerrainColumns(seed, snapshot, TerrainStyle.COASTAL_WALK)));
            return;
        }
        if (args.length == 3 && args[2].equals("walk")) {
            survey.walk();
            return;
        }
        for (int i = 2; i + 1 < args.length; i += 2) {
            survey.search(Integer.parseInt(args[i]), Integer.parseInt(args[i + 1]));
        }
    }

    private final TectonicSnapshot snapshot;
    private final TerrainColumns terrain;

    private void compare(CoastalRouteSurvey revised) {
        int[] stops = {CoastalLandscape.START_Z, CoastalLandscape.SIGNAL_Z, CoastalLandscape.PASS_Z,
                CoastalLandscape.LOOKOUT_Z, CoastalLandscape.PORT_Z};
        int[] oldStops = {27764, 27124, 27028, 26996, 26484};
        for (int i = 0; i < stops.length; i++) {
            int z = stops[i];
            Point original = point(14320, oldStops[i]);
            Point updated = revised.point(CoastalLandscape.trailX(z), z);
            System.out.printf("Stop %d original %s / revised %s | visible bay within 320 blocks: %d / %d%n",
                    i + 1, original, updated, bayViews(original), revised.bayViews(updated));
        }
        int wet = 0, steep = 0;
        for (int z = stops[4]; z < stops[0]; z++) {
            Point a = revised.point(CoastalLandscape.trailX(z), z);
            Point b = revised.point(CoastalLandscape.trailX(z + 1), z + 1);
            if (!a.dry()) wet++;
            if (Math.abs(a.y() - b.y()) > 1) steep++;
        }
        System.out.printf("Revised centerline: %d wet columns, %d steps above 1 before harbor stair%n", wet, steep);
        for (int z = CoastalLandscape.PORT_Z + 16; z <= CoastalLandscape.LOOKOUT_Z; z += 16) {
            var p = revised.point(CoastalLandscape.trailX(z), z);
            int views = revised.bayViews(p);
            if (views > 0) System.out.printf("Bay visible along coast descent: %s (%d targets)%n", p, views);
        }
    }

    private int bayViews(Point p) {
        int visible = 0;
        for (int z = 26164; z < CoastalLandscape.PORT_Z; z += 8) {
            for (int x = 14120; x <= 14520; x += 8) {
                if (Math.hypot(p.x() - x, p.z() - z) <= 320
                        && snapshot.sample(x, z).ocean() && visible(p, x, z)) visible++;
            }
        }
        return visible;
    }

    private void walk() {
        int x = 14320;
        int water = 0, steep = 0, maxStep = 0;
        for (int z = 26485; z <= 27764; z++) {
            var point = point(x, z);
            if (!point.dry()) water++;
            int step = Math.abs(point.y() - point(x, z - 1).y());
            if (step > 1) {
                steep++;
                if (steep <= 25) System.out.printf("step %d at z=%d%n", step, z);
            }
            maxStep = Math.max(maxStep, step);
        }
        System.out.printf("Centerline: %d wet columns, %d steps above 1, max %d%n", water, steep, maxStep);
        for (int z : new int[]{27764, 27124, 27028, 26996, 26964, 26932, 26900, 26868, 26484}) {
            var p = point(x, z);
            int visibleSea = 0;
            for (int dx = -240; dx <= 240; dx += 40) {
                for (int dz = -320; dz <= -64; dz += 32) {
                    int seaZ = 26484 + dz;
                    if (snapshot.sample(x + dx, seaZ).ocean() && visible(p, x + dx, seaZ)) visibleSea++;
                }
            }
            System.out.printf("%s dry=%s ocean=%s sea sight lines=%d%n", p, p.dry(), snapshot.sample(x, z).ocean(), visibleSea);
        }
    }

    private boolean visible(Point from, int x, int z) {
        int steps = (int) Math.hypot(from.x() - x, from.z() - z) / 4;
        double eye = from.y() + 2.6;
        for (int i = 1; i < steps; i++) {
            double t = i / (double) steps;
            int rx = (int) Math.round(from.x() + t * (x - from.x()));
            int rz = (int) Math.round(from.z() + t * (z - from.z()));
            if (terrain.sample(rx, rz).ground() + 1 > eye + t * (TerrainColumns.SEA_LEVEL + 0.3 - eye))
                return false;
        }
        return true;
    }

    private CoastalRouteSurvey(TectonicSnapshot snapshot, TerrainColumns terrain) {
        this.snapshot = snapshot;
        this.terrain = terrain;
    }

    private void search(int centerX, int centerZ) {
        var choices = new ArrayList<Route>();
        for (int z = centerZ - 768; z <= centerZ + 768; z += STEP) {
            for (int x = centerX - 768; x <= centerX + 768; x += STEP) {
                var shore = point(x, z);
                if (!shore.dry() || shore.y() > TerrainColumns.SEA_LEVEL + 14) continue;
                for (int dz = -1; dz <= 1; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        if (dx == 0 && dz == 0 || !snapshot.sample(x + dx * 64, z + dz * 64).ocean()) continue;
                        var route = route(shore, -dx, -dz);
                        if (route != null) choices.add(route);
                    }
                }
            }
        }
        choices.sort(Comparator.comparingDouble(Route::score).reversed());
        List<Route> accepted = new ArrayList<>();
        System.out.printf("Search %d %d: %d crossings%n", centerX, centerZ, choices.size());
        for (var route : choices) {
            if (accepted.stream().anyMatch(other -> other.port().distance(route.port()) < 192)) continue;
            accepted.add(route);
            System.out.printf("  score %.1f: port %s pass %s forest %s trailhead %s [shore→inland %d,%d]%n",
                    route.score(), route.port(), route.pass(), route.forest(), route.start(), route.dx(), route.dz());
            if (accepted.size() == 3) break;
        }
    }

    private Route route(Point port, int dx, int dz) {
        var line = new ArrayList<Point>();
        line.add(port);
        int crest = 0;
        double gradePenalty = 0;
        for (int i = 1; i <= 40; i++) {
            var p = point(port.x() + i * dx * STEP, port.z() + i * dz * STEP);
            if (!p.dry()) break;
            gradePenalty += Math.max(0, Math.abs(p.y() - line.get(i - 1).y()) - 16);
            line.add(p);
            if (p.y() > line.get(crest).y()) crest = i;
        }
        if (crest < 4 || crest + 8 >= line.size()) return null;
        Point pass = line.get(crest), start = line.get(line.size() - 1), forest = null;
        double bestForest = Double.NEGATIVE_INFINITY;
        for (int i = crest + 3; i < line.size() - 2; i++) {
            Point p = line.get(i);
            if (p.snow() == 0 && !p.biome().contains("TAIGA") && !p.biome().contains("GROVE")) continue;
            double quality = (p.biome().contains("GROVE") || p.biome().contains("TAIGA") ? 40 : 0)
                    + (p.snow() > 0 ? 20 : 0) - Math.abs(35 - (pass.y() - p.y()));
            if (quality > bestForest) { forest = p; bestForest = quality; }
        }
        if (forest == null || pass.y() - port.y() < 54 || pass.y() - start.y() < 30) return null;
        double score = pass.y() - port.y() + 0.6 * (pass.y() - start.y()) + bestForest
                - gradePenalty * 0.7 - Math.abs(crest - 14) * 2;
        return new Route(port, pass, forest, start, dx, dz, score);
    }

    private Point point(int x, int z) {
        var c = terrain.sample(x, z);
        return new Point(x, z, c.ground(), c.water() <= c.ground(), c.snowLayers(), c.biome().name());
    }

    private record Route(Point port, Point pass, Point forest, Point start, int dx, int dz, double score) {}

    private record Point(int x, int z, int y, boolean dry, int snow, String biome) {
        double distance(Point other) { return Math.hypot(x - other.x, z - other.z); }

        @Override public String toString() {
            return "(%d %d %d %s snow=%d)".formatted(WORLD.center(x), y + 1, WORLD.center(z), biome, snow);
        }
    }
}
