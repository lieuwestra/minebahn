package dev.minebahn.map;

import dev.minebahn.plan.NetworkPlanner;
import dev.minebahn.plan.Marker;
import dev.minebahn.plan.Road;
import dev.minebahn.plan.Road.Dock;
import dev.minebahn.plan.Road.Kind;
import dev.minebahn.plan.Road.Point;
import dev.minebahn.plan.Settings;
import dev.minebahn.plan.VillageGraph.Link;
import dev.minebahn.plan.VillageGraph.Node;
import dev.minebahn.terrain.TerrainOracle;
import dev.minebahn.terrain.TerrainOracle.Box;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/** Draws the planned network as an image, without generating any land. */
public final class RoadMap {

    /** Height is looked up once per this many blocks; it only serves the hill shading. */
    private static final int RELIEF = 32;

    /** Roads can bend this far away from the straight line between their villages and still be drawn. */
    private static final int BEND = 200;

    private static final Map<Kind, Color> COLORS = Map.of(
        Kind.ROAD, new Color(0x5b2a00), Kind.FORD, new Color(0x00e5ff), Kind.FERRY, new Color(0xffffff), Kind.ICE, new Color(0x7a5cff), Kind.GAP, new Color(0xff2bd6));

    private RoadMap() {}

    /** Plans the roads in a square, including those that only pass through it. */
    public static List<Road> plan(NetworkPlanner planner, int centerX, int centerZ, int radius, ExecutorService pool) throws Exception {
        List<Node> villages = planner.villagesIn(centerX - radius, centerZ - radius, centerX + radius, centerZ + radius);
        Set<Link> links = new LinkedHashSet<>();
        int reach = radius + Settings.DEFAULT.maxLinkLength() / 2;
        planner.villagesIn(centerX - reach, centerZ - reach, centerX + reach, centerZ + reach).forEach(v ->
            planner.links(v).stream().filter(l -> touches(l, centerX, centerZ, radius + BEND)).forEach(links::add));
        List<Future<Optional<Road>>> jobs = new ArrayList<>();
        links.forEach(l -> jobs.add(pool.submit(() -> planner.road(l))));
        villages.forEach(v -> jobs.add(pool.submit(() -> planner.dockRoad(v))));
        List<Road> roads = new ArrayList<>();
        for (Future<Optional<Road>> job : jobs) {
            job.get().ifPresent(roads::add);
        }
        return roads;
    }

    private static boolean touches(Link link, int x, int z, int radius) {
        for (int k = 0; k <= 100; k++) {
            if (Math.abs(link.a().x() + (link.b().x() - link.a().x()) * k / 100.0 - x) <= radius
                && Math.abs(link.a().z() + (link.b().z() - link.a().z()) * k / 100.0 - z) <= radius) {
                return true;
            }
        }
        return false;
    }

    /** Looks for mistakes and sums up what was planned. */
    public static List<String> check(NetworkPlanner planner, List<Road> roads) {
        List<String> out = new ArrayList<>();
        int crossings = 0;
        for (int i = 0; i < roads.size(); i++) {
            for (int j = i + 1; j < roads.size(); j++) {
                crossings += crossings(roads.get(i), roads.get(j), out);
            }
        }
        int inHouse = 0, all = 0, steep = 0, deep = 0;
        List<Double> work = new ArrayList<>();
        double detour = 0;
        int links = 0;
        for (Road road : roads) {
            List<Box> pieces = new ArrayList<>();
            (road.link() == null ? List.of(road.village()) : List.of(road.link().a(), road.link().b()))
                .forEach(v -> pieces.addAll(planner.layout(v).pieces()));
            List<Point> points = road.points();
            for (int i = 0; i < points.size(); i++) {
                Point p = points.get(i);
                all++;
                if (i > 1 && i < points.size() - 2 && pieces.stream().anyMatch(b -> b.near(p.x(), p.z(), 0))) inHouse++;
                if (p.kind() == Kind.ROAD) work.add(p.y() - p.ground());
                if (i > 0 && Math.abs(p.y() - points.get(i - 1).y()) > 2.001) steep++;
                if (p.kind() == Kind.ROAD && Math.abs(p.y() - p.ground()) > 10) deep++;
            }
            if (road.link() != null) {
                links++;
                detour += points.size() * 4 / road.link().length();
            }
        }
        int[] fills = new int[5], cuts = new int[5];
        long half = 0, stairs = 0, heights = 0;
        for (Road road : roads) {
            for (int i = 1; i < road.points().size(); i++) {
                Point p = road.points().get(i);
                if (p.kind() != Kind.ROAD || road.points().get(i - 1).kind() != Kind.ROAD) continue;
                double off = p.y() - p.ground();
                (off < 0 ? cuts : fills)[Math.abs(off) <= 1 ? 0 : Math.abs(off) <= 3 ? 1 : Math.abs(off) <= 6 ? 2 : Math.abs(off) <= 12 ? 3 : 4]++;
                for (int k = 0; k < 4; k++) {
                    int h = road.heights().at(i, (k + 0.5) / 4);
                    heights++;
                    if (h % 2 != 0) half++;
                    if (k > 0 && Math.abs(h - road.heights().at(i, (k - 0.5) / 4)) == 2) stairs++;
                }
            }
        }
        out.add("points cut up to 1 | 3 | 6 | 12 | more: %s, filled: %s; on slabs %.1f%%, stairs %.1f%%".formatted(Arrays.toString(cuts), Arrays.toString(fills),
            100.0 * half / Math.max(1, heights), 100.0 * stairs / Math.max(1, heights)));
        out.add("crossings %d, points inside a village building or street %d of %d, points on stairs %d, cut or fill over 10: %d".formatted(crossings, inHouse, all, steep, deep));
        double[] sorted = work.stream().mapToDouble(Math::abs).sorted().toArray();
        if (sorted.length > 0) {
            out.add("height change on land: median %.1f, p90 %.1f, p99 %.1f, most cut %.1f, most fill %.1f; road length / straight line %.2f".formatted(
                sorted[sorted.length / 2], sorted[(int) (sorted.length * .9)], sorted[(int) (sorted.length * .99)],
                -work.stream().mapToDouble(d -> d).min().orElse(0), work.stream().mapToDouble(d -> d).max().orElse(0), detour / Math.max(1, links)));
        }
        StringBuilder kinds = new StringBuilder("length in blocks:");
        for (Kind kind : Kind.values()) {
            long sections = roads.stream().flatMap(r -> r.sections().stream()).filter(s -> s.kind() == kind).count();
            kinds.append(" %s %.0f in %d parts,".formatted(kind, roads.stream().mapToDouble(r -> r.length(kind)).sum(), sections));
        }
        out.add(kinds + " docks " + roads.stream().mapToInt(r -> r.docks().size()).sum());
        int[] limits = {8, 16, 24, 32, 40, 48, 64, 100, 200, 500, 4000}, widths = new int[limits.length];
        for (Road road : roads) {
            for (Road.Section s : road.sections()) {
                if (s.kind() != Kind.FORD && s.kind() != Kind.FERRY) continue;
                int k = 0;
                while ((s.to() - s.from() + 1) * 4 > limits[k]) k++;
                widths[k]++;
            }
        }
        out.add("water crossings up to " + Arrays.toString(limits) + " blocks wide: " + Arrays.toString(widths));
        out.add("notes " + planner.notes());
        return out;
    }

    private static int crossings(Road a, Road b, List<String> out) {
        int found = 0;
        List<Point> p = a.points(), q = b.points();
        for (int i = 1; i < p.size(); i++) {
            for (int j = 1; j < q.size(); j++) {
                Point s = q.get(j - 1), t = q.get(j), u = p.get(i - 1), v = p.get(i);
                if (Math.abs(s.x() - u.x()) > 10 || Math.abs(s.z() - u.z()) > 10) continue;
                double d1 = side(s, t, u), d2 = side(s, t, v), d3 = side(u, v, s), d4 = side(u, v, t);
                if (d1 * d2 < -1e-6 && d3 * d4 < -1e-6) {
                    found++;
                    out.add("CROSSING at %.0f %.0f between %s and %s".formatted(u.x(), u.z(), a.link(), b.link()));
                }
            }
        }
        return found;
    }

    private static double side(Point a, Point b, Point p) {
        return (b.x() - a.x()) * (p.z() - a.z()) - (b.z() - a.z()) * (p.x() - a.x());
    }

    public static BufferedImage draw(TerrainOracle oracle, NetworkPlanner planner, List<Road> roads,
                                     int centerX, int centerZ, int radius, double blocksPerPixel, ExecutorService pool) throws Exception {
        int size = (int) (2 * radius / blocksPerPixel);
        int left = centerX - radius, top = centerZ - radius, cells = 2 * radius / RELIEF + 3;
        int[][] height = new int[cells][cells];
        List<Future<?>> jobs = new ArrayList<>();
        for (int i = 0; i < cells; i++) {
            int row = i;
            jobs.add(pool.submit(() -> {
                for (int j = 0; j < cells; j++) height[row][j] = oracle.column(left + row * RELIEF, top + j * RELIEF).surfaceY();
            }));
        }
        for (Future<?> job : jobs) job.get();
        jobs.clear();
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
        int[][] pixels = new int[size][];
        for (int k = 0; k < size; k++) {
            int py = k;
            jobs.add(pool.submit(() -> {
                int[] line = new int[size];
                for (int px = 0; px < size; px++) {
                    double x = px * blocksPerPixel, z = py * blocksPerPixel;
                    int i = (int) (x / RELIEF), j = (int) (z / RELIEF);
                    double slope = height[i + 1][j] - height[i][j] + height[i][j + 1] - height[i][j];
                    int y = height[i][j];
                    line[px] = shade(color(oracle.biome((int) (left + x), Math.max(y, 62), (int) (top + z))), slope);
                }
                pixels[py] = line;
            }));
        }
        for (Future<?> job : jobs) job.get();
        for (int y = 0; y < size; y++) image.setRGB(0, y, size, 1, pixels[y], 0, size);

        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.scale(1 / blocksPerPixel, 1 / blocksPerPixel);
        g.translate(-left, -top);
        float px = (float) blocksPerPixel;
        for (Node v : new TreeSet<>(planner.villagesIn(left, top, left + 2 * radius, top + 2 * radius))) {
            g.setColor(new Color(0xd01818));
            for (Box b : planner.layout(v).pieces()) g.fillRect(b.minX(), b.minZ(), b.maxX() - b.minX() + 1, b.maxZ() - b.minZ() + 1);
            g.setStroke(new BasicStroke(1.5f * px));
            g.draw(new Ellipse2D.Double(v.x() - 14 * px, v.z() - 14 * px, 28 * px, 28 * px));
        }
        for (Road road : roads) {
            for (int i = 1; i < road.points().size(); i++) {
                Point a = road.points().get(i - 1), b = road.points().get(i);
                Kind kind = b.kind();
                if (kind != Kind.ROAD && kind != Kind.FORD && i / 5 % 2 == 0) continue;
                g.setStroke(new BasicStroke((kind == Kind.ROAD ? 2.2f : kind == Kind.FORD ? 5f : 2f) * px));
                g.setColor(COLORS.get(kind));
                g.draw(new Line2D.Double(a.x(), a.z(), b.x(), b.z()));
            }
        }
        for (Road road : roads) {
            for (Dock d : road.docks()) {
                g.setColor(Color.BLACK);
                g.fill(new Ellipse2D.Double(d.x() - 4.5 * px, d.z() - 4.5 * px, 9 * px, 9 * px));
                g.setColor(road.link() == null ? new Color(0xff9d00) : new Color(0xffe600));
                g.fill(new Ellipse2D.Double(d.x() - 3.2 * px, d.z() - 3.2 * px, 6.4 * px, 6.4 * px));
            }
        }
        for (Road road : roads) {
            for (Marker m : road.markers()) {
                g.setColor(Color.BLACK);
                g.fill(new Rectangle2D.Double(m.x() - 3 * px, m.z() - 3 * px, 6 * px, 6 * px));
                g.setColor(m.type() == Marker.Type.BEACON ? new Color(0xff5a1f) : Color.WHITE);
                g.fill(new Rectangle2D.Double(m.x() - 2 * px, m.z() - 2 * px, 4 * px, 4 * px));
            }
        }
        g.dispose();
        return image;
    }

    private static int shade(int rgb, double slope) {
        double f = Math.clamp(1 + slope * 0.012, 0.6, 1.3);
        int r = (int) Math.min(255, (rgb >> 16 & 255) * f), g = (int) Math.min(255, (rgb >> 8 & 255) * f), b = (int) Math.min(255, (rgb & 255) * f);
        return r << 16 | g << 8 | b;
    }

    private static int color(String biome) {
        if (biome.contains("deep") && biome.endsWith("ocean")) return 0x2f5f9e;
        if (biome.endsWith("ocean")) return 0x4a80c0;
        if (biome.contains("river")) return 0x6aa3dc;
        if (biome.contains("jungle")) return 0x2f9e2f;
        if (biome.contains("swamp")) return 0x55683a;
        if (biome.contains("beach") || biome.contains("shore")) return 0xf0e2ae;
        if (biome.contains("desert")) return 0xe8d18a;
        if (biome.contains("badlands")) return 0xcf8a50;
        if (biome.contains("savanna")) return 0xc5bd6a;
        if (biome.contains("snow") || biome.contains("ice") || biome.contains("frozen") || biome.contains("grove")) return 0xe4edf0;
        if (biome.contains("peaks") || biome.contains("windswept") || biome.contains("stony")) return 0xb3b0a8;
        if (biome.contains("taiga")) return 0x84a888;
        if (biome.contains("forest") || biome.contains("garden")) return 0x93bd7c;
        return 0xb9d896;
    }
}
