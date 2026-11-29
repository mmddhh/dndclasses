package mdh.dndclasses.worldgen.terrain;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Line2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.imageio.ImageIO;

/** Development atlas. Reads the immutable snapshot without running world generation. */
final class TectonicWorldAtlas {
    private static final int TILE = TectonicPrototype.TILE_CELLS;
    private static final Set<Path> EXPORTING = ConcurrentHashMap.newKeySet();
    private static final System.Logger LOG = System.getLogger(TectonicWorldAtlas.class.getName());

    static void schedule(Path saveRoot, long seed, TectonicSnapshot map) {
        Path dir = saveRoot.resolve("tectonic-preview").toAbsolutePath().normalize();
        Path marker = dir.resolve("complete-" + seed + ".txt");
        if (Files.isRegularFile(marker) && Files.isRegularFile(dir.resolve("index.html"))) return;
        if (!EXPORTING.add(dir)) return;
        Thread worker = new Thread(() -> {
            try {
                export(dir, seed, map);
                Files.writeString(marker, "seed=" + seed + "\n");
                LOG.log(System.Logger.Level.INFO, "Tectonic atlas: " + dir.resolve("index.html"));
            } catch (IOException | RuntimeException e) {
                LOG.log(System.Logger.Level.WARNING, "Could not export tectonic atlas to " + dir, e);
            } finally {
                EXPORTING.remove(dir);
            }
        }, "D&D tectonic atlas");
        worker.setDaemon(true);
        worker.start();
    }

    private static void export(Path dir, long seed, TectonicSnapshot map) throws IOException {
        Path grid = Files.createDirectories(dir.resolve("32"));
        int side = map.gridSide();
        for (String name : new String[]{"step-15", "drainage"}) {
            boolean drainage = name.equals("drainage");
            Path tiles = Files.createDirectories(grid.resolve("tiles").resolve(name));
            write(grid.resolve(name + ".png"), map, 0, 0, side, side, drainage ? 2 : 1, drainage);
            for (int z = 0; z < side; z += TILE) {
                for (int x = 0; x < side; x += TILE) {
                    write(tiles.resolve(x / TILE + "-" + z / TILE + ".png"), map, x, z,
                            Math.min(TILE, side - x), Math.min(TILE, side - z), drainage ? 8 : 4, drainage);
                }
            }
        }
        Files.writeString(grid.resolve("summary.txt"), "seed=" + seed
                + "\ngrid cell size (blocks)=32\niterations=15\nrequested land fraction=0.6\n");
        TectonicPrototype.writeSnapshotPage(dir, seed);
    }

    private static void write(Path path, TectonicSnapshot map, int x0, int z0, int width, int height,
                              int pixels, boolean drainage) throws IOException {
        var image = new BufferedImage(width * pixels, height * pixels, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        int side = map.gridSide();
        try {
            for (int z = 0; z < height; z++) {
                for (int x = 0; x < width; x++) {
                    int i = (z0 + z) * side + x0 + x;
                    g.setColor(color(map, i, drainage));
                    g.fillRect(x * pixels, z * pixels, pixels, pixels);
                }
            }
            if (drainage) {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(new Color(0x35c7ee));
                var line = new Line2D.Double();
                for (int z = -1; z <= height; z++) {
                    for (int x = -1; x <= width; x++) {
                        int i = Math.floorMod(z0 + z, side) * side + Math.floorMod(x0 + x, side);
                        int d = map.riverDirection(i);
                        if (d < 0) continue;
                        double a = (x + 0.5) * pixels, b = (z + 0.5) * pixels;
                        g.setStroke(new BasicStroke(Math.max(1, map.riverRadius(i) * pixels / 16f),
                                BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                        line.setLine(a, b, a + TectonicSnapshot.riverDx(d) * pixels,
                                b + TectonicSnapshot.riverDz(d) * pixels);
                        g.draw(line);
                    }
                }
            }
        } finally {
            g.dispose();
        }
        if (!ImageIO.write(image, "png", path.toFile())) throw new IOException("No PNG writer for " + path);
    }

    private static Color color(TectonicSnapshot map, int i, boolean drainage) {
        float elevation = map.elevation(i);
        if (map.oceanCell(i)) return new Color(28, (int) (104 + Math.max(-65, Math.min(0, elevation))), 152);
        if (drainage && map.lakeCell(i)) return new Color(0x458be9);
        float rock = Math.max(0, Math.min(1, elevation / 110));
        return new Color((int) (72 + 155 * rock), (int) (119 + 109 * rock), (int) (79 + 155 * rock));
    }
}
