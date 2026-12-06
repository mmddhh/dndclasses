package mdh.dndclasses.worldgen.terrain;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;

/** Same seed, sampling bounds and viewing direction for all three terrain versions. */
final class TectonicComparison {
    private static final int SIZE = 384, STEP = 3;

    static void write(Path dir, long seed, TectonicSnapshot map, TerrainColumns full) throws IOException {
        var old = new TerrainColumns(seed, map, TerrainColumns.Geomorphology.LEGACY, null);
        var bare = new TerrainColumns(seed, map, TerrainColumns.Geomorphology.STRUCTURE, full.valleys());
        var html = new StringBuilder("""
                <!doctype html><html lang="zh-CN"><meta charset="utf-8"><title>地貌对照</title>
                <style>body{background:#17232a;color:#f4f5f6;font:1rem system-ui;margin:2rem}
                a{color:#a4daf3}.row{display:grid;grid-template-columns:repeat(3,minmax(230px,1fr));gap:1rem}
                figure{margin:0}img{width:100%;display:block;margin:.5rem 0}</style>
                <a href="blocks.html">返回方块采样</a><h1>同一地点的三版地貌</h1>
                <p>三列分别为旧版、新版结构裸地、新版含岩坡细节与积雪。上排图为北朝上；下图从同一低处沿指定方向看地形（等角度扫描，无植被）。</p>
                """);
        html.append("<p>种子 ").append(seed).append("</p>");
        var views = full.valleys().views();
        if (!views.isEmpty()) {
            var view = views.get(0);
            int dx = WorldTopology.standard().delta(view.x(), view.headX());
            int dz = WorldTopology.standard().delta(view.z(), view.headZ());
            compare(dir, html, "valley", "主河与支谷", view.x(), view.z(), dx, dz, old, bare, full);
        } else {
            html.append("<p>本种子没有符合落差和长度条件的支谷验收点。</p>");
        }
        int side = map.gridSide(), summit = -1;
        int crest = TerrainColumns.MIN_Y;
        for (int i = 0; i < side * side; i++) {
            if (map.elevation(i) <= TectonicMountains.WHITE || map.oceanCell(i) || map.lakeCell(i)) continue;
            int y = full.sample(i % side * 32 + 16, i / side * 32 + 16).ground();
            if (y > crest) {
                summit = i;
                crest = y;
            }
        }
        if (summit >= 0) {
            int x = summit % side * 32 + 16, z = summit / side * 32 + 16, ox = x, oz = z - 400;
            double bestView = Double.NEGATIVE_INFINITY;
            for (int dz = -480; dz <= 480; dz += 120) for (int dx = -480; dx <= 480; dx += 120) {
                if (dx * dx + dz * dz < 270 * 270 || dx * dx + dz * dz > 570 * 570) continue;
                var c = full.sample(x + dx, z + dz);
                if (c.water() > c.ground()) continue;
                int eye = c.ground() + 5;
                double distance = Math.hypot(dx, dz);
                double angle = (crest - eye) / distance;
                double foreground = -1;
                for (int step = 1; step < 12; step++) {
                    double along = step / 12.0;
                    int ground = full.sample(x + (int) Math.round(dx * (1 - along)),
                            z + (int) Math.round(dz * (1 - along))).ground();
                    foreground = Math.max(foreground, (ground - eye) / (distance * along));
                }
                double score = angle - 2 * Math.max(0, foreground - angle);
                if (score <= bestView) continue;
                bestView = score;
                ox = x + dx;
                oz = z + dz;
            }
            compare(dir, html, "range", "山系与坡脚", x, z, x - ox, z - oz, ox, oz, old, bare, full);
        }
        var rift = map.riftView();
        if (rift != null) compare(dir, html, "rift", "断陷盆地与门槛", rift.x(), rift.z(), 1, 1, old, bare, full);
        var chasm = map.faultView();
        if (chasm != null) compare(dir, html, "chasm", "狭深巨壑", chasm.x(), chasm.z(), 1, 1, old, bare, full);
        if (seed == 4978040436583928044L) {
            compare(dir, html, "snow-wall", "原雪地断墙", 24880, 1518, -1, -3, 24870, 1575, old, bare, full);
            compare(dir, html, "chasm-bend", "原巨壑急弯", -30723, -18067, -2, 1, old, bare, full);
        }
        Files.writeString(dir.resolve("landforms.html"), html.append("</html>"));
    }

    private static void compare(Path dir, StringBuilder html, String id, String label, int x, int z,
                                int dx, int dz, TerrainColumns... versions) throws IOException {
        double len = Math.hypot(dx, dz);
        compare(dir, html, id, label, x, z, dx, dz, x - (int) Math.round(dx / len * 26),
                z - (int) Math.round(dz / len * 26), versions);
    }

    private static void compare(Path dir, StringBuilder html, String id, String label, int x, int z,
                                int dx, int dz, int ox, int oz, TerrainColumns... versions) throws IOException {
        var grid = WorldTopology.standard();
        double len = Math.hypot(dx, dz), fx = dx / len, fz = dz / len;
        int eye = TerrainColumns.MIN_Y;
        for (var cols : versions) {
            var c = cols.sample(ox, oz);
            eye = Math.max(eye, Math.max(c.ground(), c.water()));
        }
        eye += 5;
        var target = versions[2].sample(x, z);
        double tilt = len > 100 ? Math.atan2(Math.max(target.water(), target.ground()) - eye, len) * 0.58 : 0;
        html.append("<h2>").append(label).append("</h2><p>机位 <code>/tp @s ")
                .append(grid.center(ox)).append(' ').append(eye).append(' ').append(grid.center(oz)).append(' ')
                .append(Math.round(Math.toDegrees(Math.atan2(-fx, fz)))).append(' ')
                .append(Math.round(-Math.toDegrees(tilt))).append("</code></p><div class=\"row\">");
        String[] names = {"旧版", "新版结构裸地", "新版含细节"};
        for (int i = 0; i < versions.length; i++) {
            String plan = id + "-" + i + "-plan.png", eyeView = id + "-" + i + "-view.png";
            ImageIO.write(plan(versions[i], x, z, i == 2), "png", dir.resolve(plan).toFile());
            ImageIO.write(view(versions[i], ox, oz, eye, fx, fz, tilt, i == 2), "png", dir.resolve(eyeView).toFile());
            html.append("<figure><figcaption>").append(names[i]).append("</figcaption><img src=\"")
                    .append(plan).append("\" alt=\"俯视图\"><img src=\"").append(eyeView).append("\" alt=\"地平线图\"></figure>");
        }
        html.append("</div>");
    }

    private static BufferedImage plan(TerrainColumns cols, int x, int z, boolean detail) {
        var image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
        int[][] ground = new int[SIZE + 1][SIZE + 1];
        for (int j = 0; j <= SIZE; j++) for (int i = 0; i <= SIZE; i++)
            ground[j][i] = cols.sample(x + (i - SIZE / 2) * STEP, z + (j - SIZE / 2) * STEP).ground();
        for (int j = 0; j < SIZE; j++) for (int i = 0; i < SIZE; i++) {
            var c = cols.sample(x + (i - SIZE / 2) * STEP, z + (j - SIZE / 2) * STEP);
            int shade = 5 * (ground[j + 1][i] - ground[j][i + 1]);
            if (i > 0 && j > 0) {
                shade = (shade + 5 * (ground[j + 1][i - 1] - ground[j - 1][i + 1])) / 3;
            }
            image.setRGB(i, j, color(c, shade, detail));
        }
        return image;
    }

    private static BufferedImage view(TerrainColumns cols, int x, int z, int eye,
                                      double fx, double fz, double tilt, boolean detail) {
        int height = 256;
        double sin = Math.sin(tilt), cos = Math.cos(tilt);
        var image = new BufferedImage(SIZE, height, BufferedImage.TYPE_INT_RGB);
        for (int i = 0; i < SIZE; i++) {
            double q = (i - SIZE / 2.0) / 240;
            int filled = height;
            for (int j = 0; j < height; j++) image.setRGB(i, j, 0xb9d6e5);
            for (int d = 3; d <= 1300 && filled > 0; d += 2 + d / 170) {
                int px = x + (int) Math.round((fx - q * fz) * d), pz = z + (int) Math.round((fz + q * fx) * d);
                var c = cols.sample(px, pz);
                int top = Math.max(c.ground(), c.water()) + (detail && c.snowLayers() > 4 ? 1 : 0);
                double rise = top - eye;
                double forward = d * cos + rise * sin;
                if (forward <= 0) continue;
                int row = Math.max(0, height / 2 - (int) Math.round(210 * (rise * cos - d * sin) / forward));
                if (row >= filled) continue;
                int slope = c.ground() - cols.sample(px + 3, pz - 3).ground();
                int rgb = color(c, slope * 5, detail);
                int blended = blend(rgb, 0xb9d6e5, Math.min(0.62, d / 1700.0));
                for (int j = row; j < filled; j++) image.setRGB(i, j, blended);
                filled = row;
            }
        }
        return image;
    }

    private static int color(TerrainColumns.Column c, int shade, boolean detail) {
        if (c.water() > c.ground()) return c.river() ? 0x368bac : 0x426f9a;
        int tone = Math.max(-42, Math.min(72, (c.ground() - 100) / 4 + shade));
        if (detail && c.snowLayers() > 0) {
            double exposure = Math.max(0, Math.min(1, (shade + 24) / 70.0));
            return blend(0x889ca8, 0xf1f5f4, exposure);
        }
        if (detail && c.boulder() > 0) return 0x757879;
        return (116 + tone) << 16 | (113 + tone) << 8 | (94 + tone);
    }

    private static int blend(int a, int b, double t) {
        int color = 0;
        for (int shift = 0; shift <= 16; shift += 8) {
            color |= (int) Math.round(((a >> shift) & 255) * (1 - t) + ((b >> shift) & 255) * t) << shift;
        }
        return color;
    }
}
