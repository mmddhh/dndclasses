package mdh.dndclasses.worldgen.terrain;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Regional land profiles around lake basins, indexed by the original shoreline cells. */
final class TectonicLakeShores {
    private static final int CELL = 32, BUCKET = 128, REACH = 128;
    private final WorldTopology topology;
    private final int side, bucketSide;
    private final Map<Integer, List<Shore>> buckets = new HashMap<>();
    private final List<Volcano> volcanoes = new ArrayList<>();

    record Volcano(int x, int z, int stage) {}
    private record Shore(int x, int z, int stage, boolean volcano) {}

    TectonicLakeShores(WorldTopology topology) {
        this.topology = topology;
        side = topology.gridSize();
        bucketSide = topology.sideBlocks() / BUCKET;
    }

    void add(int[] cells, int count, int stage, int originalStage, float[] heights, byte[] surface) {
        List<Integer> boundary = new ArrayList<>();
        double outerHigh = Double.NEGATIVE_INFINITY, lakeHeight = 0;
        boolean inland = true;
        for (int i = 0; i < count; i++) {
            int cell = cells[i], col = cell % side, row = cell / side;
            lakeHeight += heights[cell] + TectonicSnapshot.SEA;
            if (surface[key(col - 1, row)] == 2 && surface[key(col + 1, row)] == 2
                    && surface[key(col, row - 1)] == 2 && surface[key(col, row + 1)] == 2) continue;
            boundary.add(cell);
            for (int dz = -4; dz <= 4; dz++) for (int dx = -4; dx <= 4; dx++) {
                if (Math.max(Math.abs(dx), Math.abs(dz)) < 2) continue;
                int other = key(col + dx, row + dz);
                if (surface[other] == 1) inland = false;
                if (surface[other] == 0) outerHigh = Math.max(outerHigh, heights[other] + TectonicSnapshot.SEA);
            }
        }
        // Compare the lake site with terrain beyond its immediate rim, where the outer flank belongs.
        double site = Math.max(originalStage, lakeHeight / count);
        boolean volcano = inland && site >= TectonicSnapshot.SEA + 12 && site >= outerHigh + 2
                && Double.isFinite(outerHigh);
        if (volcano) {
            int cell = cells[0];
            volcanoes.add(new Volcano(cell % side * CELL + 16, cell / side * CELL + 16, stage));
        }
        for (int cell : boundary) {
            int x = cell % side * CELL + 16, z = cell / side * CELL + 16;
            var shore = new Shore(x, z, stage, volcano);
            for (int bz = bucket(z - REACH); bz <= bucket(z + REACH); bz++) {
                for (int bx = bucket(x - REACH); bx <= bucket(x + REACH); bx++) {
                    buckets.computeIfAbsent(bucketKey(bx, bz), ignored -> new ArrayList<>()).add(shore);
                }
            }
        }
    }

    List<Volcano> volcanoes() { return List.copyOf(volcanoes); }

    double elevation(int x, int z, double ground, double riverProtection) {
        var nearby = buckets.get(bucketKey(bucket(x), bucket(z)));
        if (nearby == null) return ground;
        double nearest = REACH * REACH;
        Shore shore = null;
        for (var candidate : nearby) {
            int dx = topology.delta(candidate.x, x), dz = topology.delta(candidate.z, z);
            int squared = dx * dx + dz * dz;
            if (squared >= nearest) continue;
            nearest = squared;
            shore = candidate;
        }
        if (shore == null) return ground;
        double distance = Math.sqrt(nearest);
        // The apron joins both low shoreline ground and depressions before the next hillside.
        double apron = 1 - ease((distance - 80) / 48);
        double target = Math.max(ground, shore.stage);
        if (shore.volcano) {
            double rim = distance < 43 ? ease((distance - 22) / 21) : 1 - ease((distance - 43) / 81);
            target = shore.stage + 28 * rim;
            apron = 1 - ease((distance - 102) / 26);
        }
        return ground + (target - ground) * apron * riverProtection;
    }

    private int key(int x, int z) { return Math.floorMod(z, side) * side + Math.floorMod(x, side); }
    private int bucketKey(int x, int z) {
        return Math.floorMod(z, bucketSide) * bucketSide + Math.floorMod(x, bucketSide);
    }
    private static int bucket(int x) { return Math.floorDiv(x, BUCKET); }
    private static double ease(double value) {
        double t = Math.max(0, Math.min(1, value));
        return t * t * (3 - 2 * t);
    }
}
