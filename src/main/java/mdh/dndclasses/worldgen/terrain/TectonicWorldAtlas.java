package mdh.dndclasses.worldgen.terrain;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Line2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import javax.imageio.ImageIO;
import javax.imageio.IIOImage;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/** Development atlas. Reads the immutable snapshot without running world generation. */
final class TectonicWorldAtlas {
    private static final int TILE = TectonicPrototype.TILE_CELLS;
    private static final Set<Path> EXPORTING = ConcurrentHashMap.newKeySet();
    private static final System.Logger LOG = System.getLogger(TectonicWorldAtlas.class.getName());

    static void schedule(Path saveRoot, long seed, TectonicSnapshot map) {
        Path dir = saveRoot.resolve("tectonic-preview").toAbsolutePath().normalize();
        Path marker = dir.resolve("complete-v27-" + seed + ".txt");
        if (Files.isRegularFile(marker) && Files.isRegularFile(dir.resolve("index.html"))) return;
        if (!EXPORTING.add(dir)) return;
        Thread worker = new Thread(() -> {
            long start = System.nanoTime();
            try {
                export(dir, seed, map);
                Files.writeString(marker, "seed=" + seed + "\n");
                LOG.log(System.Logger.Level.INFO, "Tectonic atlas ({0} ms): {1}",
                        (System.nanoTime() - start) / 1_000_000, dir.resolve("index.html"));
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
        ImageWriter png = ImageIO.getImageWritersByFormatName("png").next();
        var parameters = png.getDefaultWriteParam();
        parameters.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        parameters.setCompressionQuality(0.85f);
        try {
            for (String name : new String[]{"step-15", "drainage"}) {
                boolean drainage = name.equals("drainage");
                Path tiles = Files.createDirectories(grid.resolve("tiles").resolve(name));
                write(grid.resolve(name + ".png"), map, 0, 0, side, side, drainage ? 2 : 1, drainage, png, parameters);
                for (int z = 0; z < side; z += TILE) {
                    for (int x = 0; x < side; x += TILE) {
                        write(tiles.resolve(x / TILE + "-" + z / TILE + ".png"), map, x, z,
                                Math.min(TILE, side - x), Math.min(TILE, side - z),
                                drainage ? 8 : 4, drainage, png, parameters);
                    }
                }
            }
        } finally {
            png.dispose();
        }
        Files.writeString(grid.resolve("summary.txt"), "seed=" + seed
                + "\ngrid cell size (blocks)=32\niterations=15\nrequested land fraction=0.6\n");
        writeBlockSamples(dir, seed, map);
        TectonicPrototype.writeSnapshotPage(dir, seed);
    }

    private static void writeBlockSamples(Path dir, long seed, TectonicSnapshot map) throws IOException {
        var columns = new TerrainColumns(seed, map);
        TectonicComparison.write(dir, seed, map, columns);
        StringBuilder html = new StringBuilder("""
                <!doctype html><html lang="zh-CN"><meta charset="utf-8"><title>Minecraft 方块采样</title>
                <style>body{background:#17232a;color:#edf3f5;font:1rem system-ui;margin:2rem}
                a{color:#a4daf3}img{display:block;width:min(512px,100%);image-rendering:pixelated}</style>
                <a href="index.html">返回世界总图</a><h1>Minecraft 方块采样</h1>
                <p>每像素一格，上方为北。蓝色是水体，米色是沉积带，亮色代表更高。图中不包含装饰阶段的植被或结构。</p>
                """);
        html.append("<p><a href=\"landforms.html\">脊谷与裂谷 · 同坐标三版对照</a></p>");
        int side = map.gridSide(), river = -1, lake = -1, mouth = -1, shore = -1;
        for (int i = 0; i < side * side && (river < 0 || lake < 0 || mouth < 0 || shore < 0); i++) {
            if (mouth < 0 && map.riverMouth(i)) mouth = i;
            if (shore < 0 && map.lakeCell(i) && i % side + 1 < side && !map.lakeCell(i + 1)) shore = i;
            if (river < 0 && map.riverRadius(i) >= 7 && !map.oceanCell(i) && !map.lakeCell(i)) river = i;
            if (lake < 0 && map.lakeCell(i)) {
                var candidate = map.sample(i % side * 32 + 16, i / side * 32 + 16);
                if (candidate.water() > candidate.ground() && !candidate.river() && !candidate.ocean()) lake = i;
            }
        }
        if (river >= 0) {
            int d = map.riverDirection(river);
            int dx = TectonicSnapshot.riverDx(d), dz = TectonicSnapshot.riverDz(d);
            int x = river % side * 32 + 16 + dx * 12, z = river / side * 32 + 16 + dz * 12;
            blockSample(dir, html, columns, "river", "河道", x, z);
            double scale = 1 / Math.sqrt(dx * dx + dz * dz);
            profile(html, columns, x, z, -dz * scale, dx * scale, 22, "河道横截面");
        }
        if (lake >= 0) blockSample(dir, html, columns, "lake", "湖岸", lake % side * 32 + 16, lake / side * 32 + 16);
        var volcanicLakes = map.volcanicLakes();
        if (!volcanicLakes.isEmpty()) {
            var volcano = volcanicLakes.get(0);
            blockSample(dir, html, columns, "volcanic-lake", "死火山湖", volcano.x(), volcano.z(), 448);
            profile(html, columns, volcano.x(), volcano.z(), 1, 0, 208, "火山口与外坡横剖面");
        } else {
            html.append("<p>该种子未找到高于周围地形的内陆湖泊。</p>");
        }
        if (shore >= 0) {
            int x = shore % side * 32 + 32, z = shore / side * 32 + 16;
            blockSample(dir, html, columns, "lake-edge", "湖岸横剖面验收点", x, z);
            profile(html, columns, x, z, 1, 0, 72, "湖岸横剖面");
        }
        if (mouth >= 0) {
            var inlet = map.mouth(mouth);
            int x = inlet.x(), z = inlet.z(), d = map.riverDirection(mouth);
            int dx = TectonicSnapshot.riverDx(d), dz = TectonicSnapshot.riverDz(d);
            blockSample(dir, html, columns, "mouth", "河口验收点", x, z);
            double scale = 1 / Math.hypot(dx, dz);
            profile(html, columns, x, z, dx * scale, dz * scale, 72, "河口纵剖面");
        }
        TectonicDetails.Pond pond = null;
        TectonicDetails.Boulder hillBoulder = null, plateauBoulder = null;
        int ridge = -1, hills = -1, plateau = -1, snowGully = -1;
        for (int z = 128; z < WorldTopology.DEFAULT_SIDE; z += 256) {
            for (int x = 128; x < WorldTopology.DEFAULT_SIDE; x += 256) {
                var features = columns.tectonicDetails(x, z);
                if (pond == null) pond = features.pond();
                var boulder = features.boulder();
                if (boulder == null) continue;
                var c = columns.sample(boulder.x(), boulder.z());
                if (c.boulder() == 0) continue;
                if (hillBoulder == null && c.biome() == TerrainModel.Biome.HILLS) hillBoulder = boulder;
                if (plateauBoulder == null && c.biome() == TerrainModel.Biome.PLATEAU) plateauBoulder = boulder;
            }
            if (pond != null && hillBoulder != null && plateauBoulder != null) break;
        }
        if (pond != null) blockSample(dir, html, columns, "pond", "湿地水洼", pond.x(), pond.z());
        if (hillBoulder != null) blockSample(dir, html, columns, "hill-boulder", "丘陵巨石", hillBoulder.x(), hillBoulder.z(), 48);
        if (plateauBoulder != null) blockSample(dir, html, columns, "plateau-boulder", "高原巨石",
                plateauBoulder.x(), plateauBoulder.z(), 48);
        if (hillBoulder == null || plateauBoulder == null) html.append("<p>未找到")
                .append(hillBoulder == null ? "丘陵巨石" : "").append(hillBoulder == null && plateauBoulder == null ? "、" : "")
                .append(plateauBoulder == null ? "高原巨石" : "").append("的验收点。</p>");
        int crest = 0;
        int plateauWidth = -1;
        for (int i = 0; i < side * side; i++) {
            double base = map.elevation(i) + TectonicSnapshot.SEA;
            if (map.oceanCell(i) || map.lakeCell(i)) continue;
            if (base <= TectonicMountains.MOUNTAIN_START) {
                boolean hillCandidate = hills < 0 && base >= 120 && base < 135;
                boolean plateauCandidate = base >= 150 && base <= 160;
                int width = plateauCandidate ? plateauNeighbors(map, i % side, i / side, side) : -1;
                plateauCandidate = width > plateauWidth;
                if (hillCandidate || plateauCandidate) {
                    var c = columns.sample(i % side * 32 + 16, i / side * 32 + 16);
                    if (!c.bank() && c.water() < c.ground() && c.groundTemperature() > 2) {
                        if (hillCandidate && c.biome() == TerrainModel.Biome.HILLS) hills = i;
                        if (plateauCandidate && c.biome() == TerrainModel.Biome.PLATEAU) {
                            plateau = i;
                            plateauWidth = width;
                        }
                    }
                }
                continue;
            }
            var peak = columns.sample(i % side * 32 + 16, i / side * 32 + 16);
            if (peak.ground() > crest) { crest = peak.ground(); ridge = i; }
            if (snowGully < 0 && peak.alpineIce()) snowGully = i;
        }
        if (hills >= 0) uplandSample(dir, html, columns, "hills", "丘陵草甸", hills, side);
        if (plateau >= 0) uplandSample(dir, html, columns, "plateau", "开阔高原", plateau, side);
        caveSample(dir, html, columns, map);
        if (ridge >= 0) {
            int x = ridge % side * 32 + 16, z = ridge / side * 32 + 16;
            blockSample(dir, html, columns, "ridge", "高山山脊", x, z);
            profile(html, columns, x, z, 1, 0, 320, "东西截面");
            profile(html, columns, x, z, 0, 1, 320, "南北截面");
            stages(dir, html, columns, "ridge", x, z, 224);
        }
        summitSample(dir, html, columns);
        if (snowGully >= 0) {
            int x = snowGully % side * 32 + 16, z = snowGully / side * 32 + 16;
            blockSample(dir, html, columns, "snow-gully", "高山雪槽", x, z);
            stages(dir, html, columns, "snow-gully", x, z, 112);
        } else html.append("<p>未找到带高山冰的雪槽采样点。</p>");
        if (seed == 4978040436583928044L) {
            snowComparison(dir, html, columns, "snow-step", "截图雪层与台阶", 28282, 1444);
            blockSample(dir, html, columns, "shore-grid-seam", "截图湖岸复测 · 区块边缘", 26931, 2608, 160);
            blockSample(dir, html, columns, "shore-wall", "截图湖岸复测 · 原挡墙", 26407, 2208, 112);
            profile(html, columns, 26407, 2208, 0, 1, 56, "原挡墙南北剖面");
            blockSample(dir, html, columns, "shore-cliff", "截图湖岸复测 · 原陡坎", 26559, 2561, 112);
            profile(html, columns, 26559, 2561, 0, 1, 56, "原陡坎南北剖面");
            snowComparison(dir, html, columns, "f3-hills-snow", "截图丘陵雪线", 25017, 2617);
            snowComparison(dir, html, columns, "f3-crest", "F3 山脊复测", -11920, -4942);
            snowComparison(dir, html, columns, "f3-snow", "F3 雪坡复测", -15023, 267);
        } else if (ridge >= 0) {
            snowComparison(dir, html, columns, "peak-snow", "高山裸地与积雪", ridge % side * 32 + 16, ridge / side * 32 + 16);
        }
        int basin = -1, basinY = 99;
        for (int i = 0; i < side * side; i++) {
            int stage = map.alpineLakeLevel(i);
            if (stage <= basinY) continue;
            int x = i % side * 32 + 16, z = i / side * 32 + 16;
            if (columns.sample(x, z).water() != stage) continue;
            basinY = stage;
            basin = i;
        }
        if (basin >= 0) {
            int x = basin % side * 32 + 16, z = basin / side * 32 + 16;
            blockSample(dir, html, columns, "basin", "既有高山湖盆", x, z);
            stages(dir, html, columns, "basin", x, z, 112);
        } else html.append("<p>此快照未找到符合高山湖条件的既有湖盆。</p>");
        var riftView = map.riftView();
        if (riftView != null) blockSample(dir, html, columns, "rift-region", "板块断陷裂谷 · 区域全景",
                riftView.x(), riftView.z(), Math.max(448, riftView.size()));
        var chasmView = map.faultView();
        if (chasmView != null) blockSample(dir, html, columns, "chasm-region", "巨壑 · 全段走向",
                chasmView.x(), chasmView.z(), Math.max(224, chasmView.size()));
        int riftX = 0, riftZ = 0;
        TectonicFaultLines.Rift bestRift = null;
        boolean chasmFound = false;
        for (int i = 0; i < side * side; i++) {
            int flags = map.faults(i);
            if (flags == 0) continue;
            boolean east = (flags & 1) != 0;
            int x = (i % side * 32 + (east ? 32 : 16)) % WorldTopology.DEFAULT_SIDE;
            int z = (i / side * 32 + (east ? 16 : 32)) % WorldTopology.DEFAULT_SIDE;
            var rift = map.rift(x, z);
            if (bestRift == null && rift.strength() > 0.98 && map.riftWaterBuffer(x, z) > 0.98) {
                var c = columns.sample(x, z);
                if (!c.bank() && c.water() < c.ground() && map.continuousGround(x, z) - c.ground() >= 25) {
                    bestRift = rift; riftX = x; riftZ = z;
                }
            }
            if (!chasmFound && map.chasmWeight(x, z) >= 0.995) {
                var c = columns.sample(x, z);
                if (c.ground() == TectonicSnapshot.CHASM_FLOOR && c.water() < c.ground()) {
                    blockSample(dir, html, columns, "chasm", "狭深巨壑", x, z);
                    profile(html, columns, x, z, east ? 1 : 0, east ? 0 : 1, 42, "巨壑截面");
                    chasmFound = true;
                }
            }
            if (chasmFound && bestRift != null) break;
        }
        if (bestRift != null) {
            blockSample(dir, html, columns, "rift", "宽谷底与两侧断崖", riftX, riftZ, 448);
            profile(html, columns, riftX, riftZ, bestRift.nx(), bestRift.nz(), 224, "断陷裂谷横剖面");
        } else html.append("<p>未找到适合验收的陆上断陷裂谷。</p>");
        if (!chasmFound) html.append("<p>未找到触及深板岩的巨壑验收点。</p>");
        Files.writeString(dir.resolve("blocks.html"), html.append("""
                <script>
                  document.addEventListener('change', e => {
                    const line = e.target.dataset.line;
                    if (line === undefined) return;
                    e.target.closest('.stages').querySelector('[data-profile="' + line + '"]')
                      .style.display = e.target.checked ? '' : 'none';
                  });
                </script></html>
                """).toString());
    }

    private static int plateauNeighbors(TectonicSnapshot map, int x, int z, int side) {
        int count = 0;
        for (int dz = -4; dz <= 4; dz += 2) {
            for (int dx = -4; dx <= 4; dx += 2) {
                int i = Math.floorMod(z + dz, side) * side + Math.floorMod(x + dx, side);
                double y = map.elevation(i) + TectonicSnapshot.SEA;
                if (y >= 150 && y <= 160 && !map.oceanCell(i) && !map.lakeCell(i)) count++;
            }
        }
        return count;
    }

    private static void uplandSample(Path dir, StringBuilder html, TerrainColumns columns,
                                     String id, String name, int cell, int side) throws IOException {
        int x = cell % side * 32 + 16, z = cell / side * 32 + 16;
        blockSample(dir, html, columns, id, name, x, z, 448);
        profile(html, columns, x, z, 1, 0, 224, name + "东西截面");
        stages(dir, html, columns, id, x, z, 224);
    }

    private static void caveSample(Path dir, StringBuilder html, TerrainColumns columns,
                                   TectonicSnapshot map) throws IOException {
        int period = WorldTopology.DEFAULT_SIDE;
        for (int i = 1; i <= 24_000; i++) {
            int x = i * 1031 % period, z = i * 2767 % period;
            double base = map.continuousGround(x, z);
            if (base < 102 || base > 160) continue;
            var s = columns.surfaceStages(x, z);
            if (s.basin() - s.cave() < 2) continue;
            blockSample(dir, html, columns, "cave", "地表洞口过渡", x, z, 96);
            stages(dir, html, columns, "cave", x, z, 48);
            return;
        }
        html.append("<p>本次抽样未找到下切达到两格的地表洞口。</p>");
    }

    private static void summitSample(Path dir, StringBuilder html, TerrainColumns columns) throws IOException {
        TectonicRidgeLines.PeakPair best = null;
        int drop = 0;
        var topology = WorldTopology.standard();
        for (var pair : columns.peakPairs()) {
            int x = topology.center(pair.saddle().x()), z = topology.center(pair.saddle().z());
            // Keep both summits within this image and in the same playable neighborhood.
            if (Math.abs(topology.center(pair.first().x()) - x) > 320
                    || Math.abs(topology.center(pair.first().z()) - z) > 320
                    || Math.abs(topology.center(pair.second().x()) - x) > 320
                    || Math.abs(topology.center(pair.second().z()) - z) > 320) continue;
            int first = columns.sample(pair.first().x(), pair.first().z()).ground();
            int second = columns.sample(pair.second().x(), pair.second().z()).ground();
            var saddle = columns.sample(pair.saddle().x(), pair.saddle().z());
            // Faults and lakes can cut across the skeleton; they are not passes.
            if (saddle.ground() < TectonicMountains.MOUNTAIN_START || saddle.water() >= saddle.ground()) continue;
            int contrast = Math.min(first, second) - saddle.ground();
            if (contrast > drop) {
                drop = contrast;
                best = pair;
            }
        }
        if (best == null) return;
            blockSample(dir, html, columns, "summit-pair", "双峰与山鞍验收点", best.saddle().x(), best.saddle().z(), 480);
        html.append("<p>较低的峰比山鞍高 ").append(drop).append(" 格。</p><ol>");
        for (var p : new TectonicRidgeLines.CrestPoint[]{best.first(), best.saddle(), best.second()}) {
            var c = columns.sample(p.x(), p.z());
            html.append("<li>地表 Y=").append(c.ground()).append(" · <code>/tp @s ")
                    .append(topology.center(p.x())).append(' ').append(Math.max(c.ground(), c.water()) + 3)
                    .append(' ').append(topology.center(p.z())).append("</code></li>");
        }
        html.append("</ol>");
    }

    private static void stages(Path dir, StringBuilder html, TerrainColumns columns, String id,
                               int x, int z, int radius) throws IOException {
        String[] labels = {"板块底面", "塑形坡面", "岩壁纹理后", "湖盆过渡后", "洞口处理后", "连续地表", "方块地表"};
        String[] colors = {"#e4b675", "#8ed39b", "#e59eca", "#aea7fc", "#ed8768", "#87c9f5", "#ffffff"};
        int width = 2 * radius + 1;
        var csv = new StringBuilder("x,z,original,shaped,textured,basin,cave,continuous,blocks\n");
        var topology = WorldTopology.standard();
        html.append("<h3>分层剖面</h3><p>从左到右为东西或南北方向。纵轴为地表高度，可单独显示每一步。</p>");
        for (int axis = 0; axis < 2; axis++) {
            double[][] lines = new double[labels.length][width];
            double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY;
            for (int i = 0; i < width; i++) {
                int px = x + (axis == 0 ? i - radius : 0), pz = z + (axis == 1 ? i - radius : 0);
                var s = columns.surfaceStages(px, pz);
                double[] values = {s.original(), s.shaped(), s.textured(), s.basin(), s.cave(), s.finalSurface(), s.blocks()};
                csv.append(topology.center(px)).append(',').append(topology.center(pz));
                for (int k = 0; k < values.length; k++) {
                    double value = values[k];
                    lines[k][i] = value;
                    low = Math.min(low, value);
                    high = Math.max(high, value);
                    csv.append(',').append(Math.round(value * 1000) / 1000.0);
                }
                csv.append('\n');
            }
            int min = (int) Math.floor(low) - 1, max = (int) Math.ceil(high) + 1;
            html.append("<div class=\"stages\"><p>").append(axis == 0 ? "东西" : "南北")
                    .append(" · Y=").append(min).append("–").append(max).append("</p>");
            for (int k = 0; k < labels.length; k++) {
                html.append("<label style=\"color:").append(colors[k])
                        .append("\"><input type=\"checkbox\" data-line=\"").append(k)
                        .append(k == 0 || k == 1 || k == 6 ? "\" checked>" : "\">").append(labels[k]).append("</label> ");
            }
            html.append("<svg style=\"display:block;width:min(760px,100%);height:180px;background:#192830\" viewBox=\"0 0 ")
                    .append(width - 1).append(" 180\" preserveAspectRatio=\"none\">");
            for (int k = 0; k < labels.length; k++) {
                html.append("<polyline data-profile=\"").append(k).append("\"")
                        .append(k == 0 || k == 1 || k == 6 ? "" : " style=\"display:none\"")
                        .append(" fill=\"none\" vector-effect=\"non-scaling-stroke\" stroke=\"")
                        .append(colors[k]).append("\" points=\"");
                for (int i = 0; i < width; i++) {
                    int level = (int) Math.round(18000 * (max - lines[k][i]) / (max - min));
                    html.append(i).append(',').append(level / 100.0).append(' ');
                    if (k == 6 && i + 1 < width) html.append(i + 1).append(',').append(level / 100.0).append(' ');
                }
                html.append("\"/>");
            }
            html.append("</svg></div>");
        }
        String file = "surface-" + id + ".csv";
        Files.writeString(dir.resolve(file), csv);
        html.append("<p><a href=\"").append(file).append("\">下载逐格高度 CSV</a></p>");
    }

    private static void profile(StringBuilder html, TerrainColumns columns, int x, int z,
                                double dx, double dz, int radius, String label) {
        int n = 2 * radius + 1, min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
        var profile = new TerrainColumns.Column[n];
        for (int i = 0; i < n; i++) {
            var c = columns.sample(x + (int) Math.round(dx * (i - radius)), z + (int) Math.round(dz * (i - radius)));
            profile[i] = c;
            min = Math.min(min, c.ground());
            max = Math.max(max, Math.max(c.ground(), c.water()));
        }
        int bottom = min - 3, height = Math.max(8, max - bottom + 3);
        html.append("<h3>").append(label).append("</h3><p>距离：±").append(radius)
                .append(" 格 · 高度：Y=").append(bottom).append("–").append(bottom + height - 1)
                .append("</p><svg role=\"img\" aria-label=\"").append(label)
                .append("\" style=\"width:min(512px,100%);height:180px;background:#192830\" viewBox=\"0 0 ")
                .append(n).append(' ').append(height).append("\" preserveAspectRatio=\"none\">");
        for (int i = 0; i < n; i++) {
            var c = profile[i];
            int ground = c.ground() - bottom + 1;
            html.append("<rect width=\"1\" x=\"").append(i).append("\" y=\"").append(height - ground)
                    .append("\" height=\"").append(ground).append("\" fill=\"")
                    .append(c.bank() ? "#cbbc8e" : "#718b68").append("\"/>");
            if (c.water() > c.ground()) {
                int wet = c.water() - c.ground();
                html.append("<rect width=\"1\" x=\"").append(i).append("\" y=\"").append(height - ground - wet)
                        .append("\" height=\"").append(wet).append("\" fill=\"#39c7ee\"/>");
                if (c.waterTemperature() <= 0) html.append("<rect width=\"1\" height=\"1\" x=\"")
                        .append(i).append("\" y=\"").append(height - ground - wet).append("\" fill=\"#b6d9f4\"/>");
            }
        }
        html.append("</svg>");
    }

    private static void blockSample(Path dir, StringBuilder html, TerrainColumns columns,
                                    String id, String label, int x, int z) throws IOException {
        blockSample(dir, html, columns, id, label, x, z, 224);
    }

    private static void blockSample(Path dir, StringBuilder html, TerrainColumns columns,
                                    String id, String label, int x, int z, int span) throws IOException {
        blockSample(dir, html, columns, id, label, x, z, span, false);
    }

    private static void snowComparison(Path dir, StringBuilder html, TerrainColumns columns, String id,
                                       String label, int x, int z) throws IOException {
        blockSample(dir, html, columns, id + "-bare", label + " · 裸地", x, z, 112, false);
        blockSample(dir, html, columns, id + "-snow", label + " · 覆雪", x, z, 112, true);
        stages(dir, html, columns, id, x, z, 80);
    }

    private static void blockSample(Path dir, StringBuilder html, TerrainColumns columns,
                                    String id, String label, int x, int z, int span, boolean snow) throws IOException {
        int size = Math.min(512, span);
        var image = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        var topology = WorldTopology.standard();
        for (int dz = 0; dz < size; dz++) {
            for (int dx = 0; dx < size; dx++) {
                var c = columns.sample(x + dx * span / size - span / 2, z + dz * span / size - span / 2);
                int tone = Math.max(0, Math.min(155, 25 + (c.ground() - 63) / 2));
                int rgb = blockColor(c, tone);
                if (snow && c.snowLayers() > 0) {
                    int tint = 165 + 10 * c.snowLayers();
                    rgb = tint << 16 | tint << 8 | Math.min(255, tint + 8);
                }
                image.setRGB(dx, dz, rgb);
            }
        }
        String name = "blocks-" + id + ".png";
        if (!ImageIO.write(image, "png", dir.resolve(name).toFile())) throw new IOException("No PNG writer");
        html.append("<h2>").append(label).append("</h2><p>图心 X=").append(topology.center(x))
                .append(", Z=").append(topology.center(z)).append(" · 图宽 ").append(span).append(" 格</p>");
        var center = columns.sample(x, z);
        int landing = Math.max(center.ground() + (center.snowLayers() > 0 ? 1 : 0), center.water()) + 2;
        html.append("<p><code>/tp @s ").append(topology.center(x)).append(' ').append(landing)
                .append(' ').append(topology.center(z)).append("</code></p><img src=\"").append(name)
                .append("\" alt=\"").append(label).append("\">");
    }

    private static int blockColor(TerrainColumns.Column c, int tone) {
        if (c.water() > c.ground()) return c.river() ? 0x39c7ee : 0x3e82c9;
        if (c.bank()) return 0xcbbc8e;
        if (c.alpineIce()) return 0x9cd0e4;
        if (c.boulder() > 0) return 0x777c71;
        if (c.exposedRock()) {
            int shade = Math.min(185, 82 + tone / 2);
            return shade << 16 | (shade + 2) << 8 | (shade + 5);
        }
        if (c.biome() == TerrainModel.Biome.PLATEAU) {
            return (75 + tone) << 16 | (68 + tone) << 8 | (38 + tone);
        }
        return (55 + tone) << 16 | (90 + tone) << 8 | (59 + tone);
    }

    private static void write(Path path, TectonicSnapshot map, int x0, int z0, int width, int height,
                              int pixels, boolean drainage, ImageWriter png, ImageWriteParam parameters) throws IOException {
        var image = new BufferedImage(width * pixels, height * pixels, BufferedImage.TYPE_INT_RGB);
        int[] rgb = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        int stride = width * pixels;
        int side = map.gridSide();
        for (int z = 0; z < height; z++) {
            int row = z * pixels * stride;
            for (int x = 0; x < width; x++) {
                int i = (z0 + z) * side + x0 + x;
                int offset = row + x * pixels;
                Arrays.fill(rgb, offset, offset + pixels, color(map, i, drainage));
            }
            for (int y = 1; y < pixels; y++) {
                System.arraycopy(rgb, row, rgb, row + y * stride, stride);
            }
        }
        if (drainage) {
            Graphics2D g = image.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(new Color(0x35c7ee));
                var line = new Line2D.Double();
                var strokes = new BasicStroke[11];
                for (int r = 1; r < strokes.length; r++) {
                    strokes[r] = new BasicStroke(Math.max(1, r * pixels / 16f),
                            BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
                }
                for (int z = -1; z <= height; z++) {
                    for (int x = -1; x <= width; x++) {
                        int i = Math.floorMod(z0 + z, side) * side + Math.floorMod(x0 + x, side);
                        int d = map.riverDirection(i);
                        if (d < 0) continue;
                        double a = (x + 0.5) * pixels, b = (z + 0.5) * pixels;
                        g.setStroke(strokes[Math.max(1, map.riverRadius(i))]);
                        line.setLine(a, b, a + TectonicSnapshot.riverDx(d) * pixels,
                                b + TectonicSnapshot.riverDz(d) * pixels);
                        g.draw(line);
                    }
                }
            } finally {
                g.dispose();
            }
        }
        // Open a fresh file so a faster re-export cannot leave trailing bytes from an older PNG.
        try (var file = Files.newOutputStream(path); var output = new MemoryCacheImageOutputStream(file)) {
            png.setOutput(output);
            png.write(null, new IIOImage(image, null, null), parameters);
        } finally {
            png.setOutput(null);
        }
    }

    private static int color(TectonicSnapshot map, int i, boolean drainage) {
        float elevation = map.elevation(i);
        if (map.oceanCell(i)) return (28 << 16) | ((int) (104 + Math.max(-65, Math.min(0, elevation))) << 8) | 152;
        if (drainage && map.lakeCell(i)) return 0x458be9;
        double base = elevation + TectonicSnapshot.SEA;
        if (base > TectonicMountains.MOUNTAIN_START) return tint(0xe3e4ea, (base - 160) / 4, 12);
        if (base >= TectonicMountains.PLATEAU_START) return tint(0xa59761, (base - 150) / 2, 5);
        if (base >= TectonicMountains.HILL_START) return tint(0x7c9b58, (base - 100) / 4, 12);
        return tint(0x48774f, (base - TectonicSnapshot.SEA) / 4, 9);
    }

    private static int tint(int rgb, double height, int cap) {
        int light = (int) Math.max(0, Math.min(cap, height));
        return rgb + light * 0x010101;
    }
}
