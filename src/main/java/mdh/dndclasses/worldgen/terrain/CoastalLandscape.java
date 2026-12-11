package mdh.dndclasses.worldgen.terrain;

import static mdh.dndclasses.worldgen.terrain.TerrainModel.Biome.MOUNTAINS;
import static mdh.dndclasses.worldgen.terrain.TerrainModel.Biome.TAIGA;

/** A fixed-seed scene for comparing the original coastal walk to a locally shaped landscape. */
public final class CoastalLandscape {
    public static final long SEED = 4978040436583928044L;
    public static final int START_Z = 27764;
    public static final int SIGNAL_Z = 27212;
    public static final int PASS_Z = 27028;
    public static final int LOOKOUT_Z = 26736;
    public static final int PORT_Z = 26484;

    // Control points are ordered from the harbor to the inland trailhead.
    private static final int[][] TRAIL = {
            {26484, 14320, 64}, {26580, 14352, 85}, {26736, 14382, 132},
            {26838, 14357, 154}, {26924, 14308, 178}, {27028, 14318, 215},
            {27106, 14297, 191}, {27212, 14336, 169}, {27355, 14287, 151},
            {27525, 14271, 126}, {27764, 14320, 106}
    };

    private CoastalLandscape() {}

    public static int trailX(int z) { return (int) Math.round(trail(z, 1)); }

    private static double trail(int z, int field) {
        for (int i = 1; i < TRAIL.length; i++) {
            var a = TRAIL[i - 1];
            var b = TRAIL[i];
            if (z <= b[0]) return mix(a[field], b[field], smooth((z - a[0]) / (double) (b[0] - a[0])));
        }
        return TRAIL[TRAIL.length - 1][field];
    }

    static TerrainColumns.Column shape(int x, int z, TerrainColumns.Column base, TectonicMountains mountains) {
        if (x < 13960 || x > 14730 || z < 26496 || z > 27930 || base.water() >= base.ground()
                || base.river() || base.bank()) return base;
        double lateral = x - trail(z, 1);
        double range = smooth((z - 26496) / 110.0) * smooth((27930 - z) / 195.0)
                * (1 - smooth((Math.abs(lateral) - 170) / 180));
        if (range == 0) return base;

        double valley = trail(z, 2);
        double relief = flank(lateral, z, -1) + flank(lateral, z, 1);
        double valleySide = smooth((Math.abs(lateral) - 7) / 84);
        double rockGrain = (7 * mountains.noise(x + 13, z * .625, 40)
                + 2 * mountains.noise(x - 27, z, 16)) * valleySide;
        int ground = Math.max(base.water() + 1, (int) Math.round(mix(base.ground(), valley + relief + rockGrain, range)));
        boolean forest = z > 27078 && z < 27812 && Math.abs(lateral) < 71 && range > 0.55;
        boolean exposed = !forest && (relief > 31 || ground > 198);
        int snow = base.snowLayers();
        if (range > 0.48) {
            double drift = mountains.noise(x + 24, z - 37, 28);
            double snowLine = 168 + 19 * drift + (exposed ? 12 : 0);
            boolean sheltered = forest && z > 27100 && z < 27470 && (Math.abs(lateral) < 44 || drift > -0.22);
            snow = ground > snowLine || sheltered ? 4 + Math.floorMod(x * 67 ^ z * 37, 3) : 0;
        }
        return new TerrainColumns.Column(ground, base.water(), false,
                forest ? TAIGA : exposed ? MOUNTAINS : base.biome(), base.groundTemperature(),
                base.waterTemperature(), false, TerrainColumns.HEIGHT, false, 0, snow, exposed);
    }

    private static double flank(double x, int z, int side) {
        // Three distinct shoulders with gaps between them. Their toes meet the valley without a lip.
        if (side < 0) {
            return shoulder(x, z, -122, 27600, 108, 295, 82, -0.11)
                    + shoulder(x, z, -165, 27266, 123, 275, 103, 0.15)
                    + shoulder(x, z, -126, 26858, 102, 222, 82, -0.21);
        }
        return shoulder(x, z, 107, 27510, 93, 285, 98, 0.16)
                + shoulder(x, z, 142, 27030, 106, 305, 118, -0.16)
                + shoulder(x, z, 117, 26640, 99, 175, 56, 0.23);
    }

    private static double shoulder(double x, int z, int offset, int center, int width, int length,
                                   int height, double sweep) {
        double along = z - center;
        double across = (x - offset - along * sweep) / width;
        double end = smooth(1 - Math.abs(along) / length);
        return height * end * smooth(1 - Math.abs(across));
    }

    private static double smooth(double value) {
        double t = Math.max(0, Math.min(1, value));
        return t * t * (3 - 2 * t);
    }

    private static double mix(double a, double b, double t) { return a + (b - a) * t; }
}
