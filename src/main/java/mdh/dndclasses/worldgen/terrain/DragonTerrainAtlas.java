package mdh.dndclasses.worldgen.terrain;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/** Development-only height atlas for the independent Dragon Terrain world style. */
final class DragonTerrainAtlas {
    private static final int SIZE = 512;
    private static final Set<Path> RUNNING = ConcurrentHashMap.newKeySet();
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "dndclasses-dragon-atlas");
        thread.setDaemon(true);
        return thread;
    });

    private DragonTerrainAtlas() {}

    static void schedule(Path saveRoot, long seed) {
        Path directory = saveRoot.resolve("dragon-terrain-preview").resolve("seed-" + seed);
        Path marker = directory.resolve("complete-v2-" + seed + ".txt");
        if (Files.exists(marker) || !RUNNING.add(marker)) return;
        EXECUTOR.execute(() -> {
            try {
                export(directory, marker, seed);
            } catch (Exception error) {
                System.getLogger(DragonTerrainAtlas.class.getName()).log(
                        System.Logger.Level.ERROR, "Dragon terrain atlas export failed", error);
            } finally {
                RUNNING.remove(marker);
            }
        });
    }

    private static void export(Path directory, Path marker, long seed) throws IOException {
        Files.createDirectories(directory);
        var topology = WorldTopology.standard();
        var terrain = new DragonTerrain(topology, seed);
        var image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
        int[][] heights = new int[SIZE][SIZE];
        var csv = new StringBuilder("x,z,height\n");
        for (int z = 0; z < SIZE; z++) {
            int wz = (int) ((long) z * topology.sideBlocks() / SIZE);
            for (int x = 0; x < SIZE; x++) {
                int wx = (int) ((long) x * topology.sideBlocks() / SIZE);
                int height = (int) Math.round(terrain.height(wx, wz));
                heights[z][x] = height;
                image.setRGB(x, z, color(height));
                csv.append(topology.center(wx)).append(',').append(topology.center(wz)).append(',').append(height).append('\n');
            }
        }
        ImageIO.write(image, "png", directory.resolve("dragon-heightmap.png").toFile());
        Files.writeString(directory.resolve("height-samples.csv"), csv);

        var peaks = new ArrayList<int[]>();
        for (int z = 1; z < SIZE - 1; z++) {
            for (int x = 1; x < SIZE - 1; x++) {
                int h = heights[z][x];
                if (h < 175) continue;
                boolean maximum = true;
                for (int dz = -1; dz <= 1 && maximum; dz++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        if ((dx != 0 || dz != 0) && heights[z + dz][x + dx] > h) {
                            maximum = false;
                            break;
                        }
                    }
                }
                if (maximum) peaks.add(new int[]{h, x, z});
            }
        }
        peaks.sort(Comparator.comparingInt((int[] peak) -> peak[0]).reversed());
        var html = new StringBuilder("""
                <!doctype html><html lang="zh-CN"><meta charset="utf-8">
                <title>龙地形 · 离线预览</title>
                <style>body{background:#17232a;color:#edf3f5;font:1rem system-ui;margin:2rem}
                img{display:block;width:min(768px,100%);image-rendering:pixelated}
                a{color:#a4daf3}td,th{padding:.35rem .8rem;border-bottom:1px solid #53636b}</style>
                <h1>龙地形 · 离线预览</h1>
                """);
        html.append("<p>Seed ").append(seed).append(" · 512 × 512 · 每像素约 ")
                .append(topology.sideBlocks() / SIZE).append(" 格。高度图使用与游戏生成相同的大陆和板块场。</p>")
                .append("<img src=\"dragon-heightmap.png\" alt=\"龙地形高度图\">")
                .append("<p>颜色从深海蓝、低地绿、丘陵棕到高山浅灰表示高度；CSV 提供每像素坐标和高度。</p>")
                .append("<table><thead><tr><th>海拔</th><th>传送坐标</th></tr></thead><tbody>");
        int shown = 0;
        for (int[] peak : peaks) {
            int x = (int) ((long) peak[1] * topology.sideBlocks() / SIZE);
            int z = (int) ((long) peak[2] * topology.sideBlocks() / SIZE);
            html.append("<tr><td>Y=").append(peak[0]).append("</td><td><code>/tp @s ")
                    .append(topology.center(x)).append(' ').append(peak[0] + 3).append(' ')
                    .append(topology.center(z)).append("</code></td></tr>");
            if (++shown == 16) break;
        }
        html.append("</tbody></table><p><a href=\"height-samples.csv\">下载高度采样 CSV</a></p></html>");
        Files.writeString(directory.resolve("index.html"), html);
        Files.writeString(marker, "seed=" + seed + "\nstyle=dragon\n");
    }

    private static int color(int height) {
        if (height <= TerrainModel.SEA_LEVEL) {
            int d = Math.max(0, Math.min(70, (TerrainModel.SEA_LEVEL - height) / 3));
            return (18 + d / 3) << 16 | (64 + d) << 8 | (100 + d * 2);
        }
        if (height < 105) return 0x47754e + Math.min(28, height - 63) * 0x00010100;
        if (height < 160) return 0x887b54 + Math.min(45, height - 105) * 0x00010101;
        if (height < 260) return 0x77766f + Math.min(55, height - 160) * 0x00010101;
        return 0xbfc6c9;
    }
}
