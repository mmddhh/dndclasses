package mdh.dndclasses.worldgen.terrain;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/** Development atlas of the terrain columns used by the Dragon Terrain generator. */
final class DragonTerrainAtlas {
    private static final int SIZE = 512;
    private static final WorldTopology TOPOLOGY = WorldTopology.standard();
    private static final Set<Path> RUNNING = ConcurrentHashMap.newKeySet();
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "dndclasses-dragon-atlas");
        thread.setDaemon(true);
        return thread;
    });

    private DragonTerrainAtlas() {}

    static void schedule(Path saveRoot, long seed) {
        Path directory = saveRoot.resolve("dragon-terrain-preview").resolve("seed-" + seed);
        Path marker = directory.resolve("complete-v3-" + seed + ".txt");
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

    private enum Feature {
        PEAK("高山与山峰", 0xbfc6c9), PLATEAU("高原", 0xb89366), HILLS("丘陵", 0x8aab56),
        PLAINS("平原", 0x6caa60), FOREST("森林", 0x356f46), DESERT("沙漠", 0xe0c487),
        TUNDRA("寒带与雪地", 0xe0edf3), RIVER("河流", 0x37d5ff), LAKE("内陆湖泊", 0x467ee0),
        COAST("海岸", 0xe5d6a8), OCEAN("海洋", 0x1d4971);

        final String label;
        final int rgb;

        Feature(String label, int rgb) {
            this.label = label;
            this.rgb = rgb;
        }
    }

    private record Site(int x, int z, TerrainColumns.Column column, int score) {}

    static void export(Path directory, Path marker, long seed) throws IOException {
        Files.createDirectories(directory);
        var columns = new TerrainColumns(seed, TerrainStyle.DRAGON);
        var image = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
        var features = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
        var water = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
        var waterOverlay = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB);
        var sites = new EnumMap<Feature, List<Site>>(Feature.class);
        var regions = new HashSet<Long>();
        try (var csv = Files.newBufferedWriter(directory.resolve("height-samples.csv"))) {
            csv.write("x,z,height,water,terrain_biome,feature\n");
            for (int z = 0; z < SIZE; z++) {
                int wz = coordinate(z);
                for (int x = 0; x < SIZE; x++) {
                    int wx = coordinate(x);
                    var c = columns.sample(wx, wz);
                    var f = feature(c);
                    image.setRGB(x, z, heightColor(c));
                    features.setRGB(x, z, f.rgb);
                    if (c.water() > c.ground()) water.setRGB(x, z, f.rgb);
                    else water.setRGB(x, z, 0x29363a);
                    // Use each actual hydrology region once, so channels narrower than the map pixels are included.
                    if (regions.add(RegionalHydrology.previewRegion(wx, wz))) {
                        RegionalHydrology.previewPoints(wx, wz, seed, TerrainStyle.DRAGON, point -> {
                            int px = TOPOLOGY.center(point.x()), pz = TOPOLOGY.center(point.z());
                            var wet = columns.sample(px, pz);
                            var type = feature(wet);
                            if (type == Feature.RIVER || type == Feature.LAKE) {
                                int mx = pixel(px), mz = pixel(pz);
                                // Keep rivers visible when a river and a lake share one map pixel.
                                if (type == Feature.RIVER || (waterOverlay.getRGB(mx, mz) & 0xffffff) != Feature.RIVER.rgb) {
                                    waterOverlay.setRGB(mx, mz, type.rgb);
                                }
                                remember(sites, type, px, pz, wet);
                            }
                        });
                    }
                    remember(sites, f, wx, wz, c);
                    if (f == Feature.OCEAN && c.ground() >= TerrainColumns.SEA_LEVEL - 5) {
                        for (int d : new int[]{-24, 24}) {
                            var east = columns.sample(wx + d, wz);
                            var south = columns.sample(wx, wz + d);
                            if (shore(east)) {
                                remember(sites, Feature.COAST, TOPOLOGY.center(wx + d), wz, east);
                                break;
                            }
                            if (shore(south)) {
                                remember(sites, Feature.COAST, wx, TOPOLOGY.center(wz + d), south);
                                break;
                            }
                        }
                    }
                    csv.write(wx + "," + wz + "," + c.ground() + "," +
                            (c.water() > c.ground() ? c.water() : "") + "," + c.biome() + "," + f + "\n");
                }
            }
        }
        // Place sparse water samples after the coarse map, so a later dry pixel cannot erase them.
        for (int z = 0; z < SIZE; z++) {
            for (int x = 0; x < SIZE; x++) {
                int rgb = waterOverlay.getRGB(x, z) & 0xffffff;
                if (rgb != 0) {
                    features.setRGB(x, z, rgb);
                    water.setRGB(x, z, rgb);
                }
            }
        }
        for (var coast : sites.getOrDefault(Feature.COAST, List.of())) {
            features.setRGB(pixel(coast.x), pixel(coast.z), Feature.COAST.rgb);
        }
        ImageIO.write(image, "png", directory.resolve("dragon-heightmap.png").toFile());
        ImageIO.write(features, "png", directory.resolve("dragon-landforms.png").toFile());
        ImageIO.write(water, "png", directory.resolve("dragon-water.png").toFile());

        var html = new StringBuilder("""
                <!doctype html><html lang="zh-CN"><meta charset="utf-8">
                <title>龙地形 · 离线预览</title>
                <style>body{background:#17232a;color:#edf3f5;font:1rem system-ui;margin:2rem}
                img{display:block;width:min(768px,100%);image-rendering:pixelated}
                a{color:#a4daf3}td,th{padding:.35rem .8rem;border-bottom:1px solid #53636b}
                code{user-select:all}button{margin:.25rem}small{color:#bdcbd2}</style>
                <h1>龙地形 · 离线预览</h1>
                """);
        html.append("<p>种子 ").append(seed).append(" · 北在上，东在右 · 总图每像素约 ")
                .append(TOPOLOGY.sideBlocks() / SIZE)
                .append(" 格。取自游戏的地表和水文采样，不含建筑、植被等后续装饰。窄河在总图中加亮标注。</p>")
                .append("<button data-map=\"landforms\">地貌与群系</button><button data-map=\"heightmap\">海拔</button>")
                .append("<button data-map=\"water\">水文</button><img id=\"map\" src=\"dragon-landforms.png\" alt=\"龙地形总图\">")
                .append("<script>document.querySelectorAll('[data-map]').forEach(b=>b.onclick=()=>")
                .append("document.getElementById('map').src='dragon-'+b.dataset.map+'.png')</script><p>");
        for (var f : Feature.values()) {
            html.append("<a href=\"#").append(f.name()).append("\">")
                    .append("<span style=\"color:#%06x\">■</span> ".formatted(f.rgb)).append(f.label).append("</a>　");
        }
        html.append("</p><p><a href=\"height-samples.csv\">下载总图采样 CSV</a></p>")
                .append("<p>传送高度留有余量，建议在创造模式飞行验收。群系列显示生成器的地形分类；MC 群系名称以游戏内为准。</p>");
        for (var f : Feature.values()) {
            var points = sites.getOrDefault(f, List.of());
            html.append("<h2 id=\"").append(f.name()).append("\">").append(f.label).append("</h2>");
            if (points.isEmpty()) {
                html.append("<p>本次采样未找到该地貌。</p>");
                continue;
            }
            html.append("<table><thead><tr><th>地表 Y</th><th>水面 Y</th><th>地形分类</th><th>传送命令</th></tr></thead><tbody>");
            for (var site : points) {
                var c = site.column;
                int top = Math.max(c.ground(), c.water());
                html.append("<tr><td>").append(c.ground()).append("</td><td>")
                        .append(c.water() > c.ground() ? c.water() : "—")
                        .append("</td><td>").append(c.biome()).append("</td><td><code>/tp @s ")
                        .append(site.x).append(' ').append(top + 12).append(' ').append(site.z)
                        .append("</code></td></tr>");
            }
            html.append("</tbody></table>");
            detail(directory, html, columns, f, points.get(0));
        }
        html.append("</html>");
        Files.writeString(directory.resolve("index.html"), html);
        Files.writeString(marker, "seed=" + seed + "\nstyle=dragon\n");
    }

    private static boolean shore(TerrainColumns.Column c) {
        return c.ground() >= TerrainColumns.SEA_LEVEL && c.ground() <= TerrainColumns.SEA_LEVEL + 8
                && c.ground() > c.water();
    }

    private static Feature feature(TerrainColumns.Column c) {
        if (c.water() > c.ground()) {
            if (c.river()) return Feature.RIVER;
            return c.water() > TerrainColumns.SEA_LEVEL ? Feature.LAKE : Feature.OCEAN;
        }
        return switch (c.biome()) {
            case MOUNTAINS -> Feature.PEAK;
            case PLATEAU -> Feature.PLATEAU;
            case HILLS -> Feature.HILLS;
            case DESERT -> Feature.DESERT;
            case TUNDRA -> Feature.TUNDRA;
            case FOREST -> Feature.FOREST;
            default -> Feature.PLAINS;
        };
    }

    private static void remember(EnumMap<Feature, List<Site>> sites, Feature f, int x, int z,
                                 TerrainColumns.Column c) {
        var points = sites.computeIfAbsent(f, ignored -> new ArrayList<>(3));
        int score = switch (f) {
            case PEAK -> c.ground();
            case LAKE, RIVER, OCEAN -> c.water() - c.ground();
            default -> 0;
        };
        for (int i = 0; i < points.size(); i++) {
            var old = points.get(i);
            if (Math.hypot(x - old.x, z - old.z) < 960) {
                if (old.score >= score) return;
                points.remove(i);
                break;
            }
        }
        int i = 0;
        while (i < points.size() && points.get(i).score >= score) i++;
        if (i >= 3) return;
        points.add(i, new Site(x, z, c, score));
        if (points.size() > 3) points.remove(3);
    }

    private static void detail(Path directory, StringBuilder html, TerrainColumns columns,
                               Feature f, Site site) throws IOException {
        int radius = 64;
        int width = 2 * radius + 1;
        var image = new BufferedImage(width, width, BufferedImage.TYPE_INT_RGB);
        for (int z = 0; z < width; z++) {
            for (int x = 0; x < width; x++) {
                image.setRGB(x, z, heightColor(columns.sample(site.x + x - radius, site.z + z - radius)));
            }
        }
        image.setRGB(radius, radius, 0xffe54c);
        String name = "detail-" + f.name() + ".png";
        ImageIO.write(image, "png", directory.resolve(name).toFile());
        html.append("<p><small>第一个验收点周围 129 × 129 格，黄点是传送位置。</small></p><img style=\"max-width:300px\" src=\"")
                .append(name).append("\" alt=\"验收点局部图\">");
        for (int axis = 0; axis < 2; axis++) {
            var cross = new TerrainColumns.Column[width];
            int bottom = Integer.MAX_VALUE, top = Integer.MIN_VALUE;
            for (int i = 0; i < width; i++) {
                var c = columns.sample(site.x + (axis == 0 ? i - radius : 0), site.z + (axis == 1 ? i - radius : 0));
                cross[i] = c;
                bottom = Math.min(bottom, c.ground());
                top = Math.max(top, Math.max(c.ground(), c.water()));
            }
            bottom -= 2;
            top += 2;
            html.append("<p><small>").append(axis == 0 ? "西 → 东" : "北 → 南")
                    .append(" · Y=").append(bottom).append("–").append(top)
                    .append("</small></p><svg style=\"width:min(480px,100%);height:90px;background:#253640\" viewBox=\"0 0 ")
                    .append(width).append(' ').append(top - bottom + 1).append("\" preserveAspectRatio=\"none\">");
            for (int i = 0; i < width; i++) {
                var c = cross[i];
                bar(html, i, top - c.ground(), c.ground() - bottom + 1, "#849773");
                if (c.water() > c.ground()) bar(html, i, top - c.water(), c.water() - c.ground(), "#50bfee");
            }
            bar(html, radius, 0, 2, "#ffe54c");
            html.append("</svg>");
        }
    }

    private static void bar(StringBuilder html, int x, int y, int h, String fill) {
        html.append("<rect width=\"1\" x=\"").append(x).append("\" y=\"").append(y)
                .append("\" height=\"").append(h).append("\" fill=\"").append(fill).append("\"/>");
    }

    private static int coordinate(int pixel) {
        return pixel * TOPOLOGY.sideBlocks() / SIZE - TOPOLOGY.sideBlocks() / 2;
    }

    private static int pixel(int coordinate) {
        return (coordinate + TOPOLOGY.sideBlocks() / 2) * SIZE / TOPOLOGY.sideBlocks();
    }

    private static int heightColor(TerrainColumns.Column column) {
        if (column.water() > column.ground()) return feature(column).rgb;
        int height = column.ground();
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
