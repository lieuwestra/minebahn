package dev.minebahn.probe;

import dev.minebahn.map.RoadMap;
import dev.minebahn.plan.NetworkPlanner;
import dev.minebahn.plan.Road;
import dev.minebahn.plan.Road.Kind;
import dev.minebahn.plan.Road.Point;
import dev.minebahn.plan.Settings;
import dev.minebahn.plan.VillageGraph.Node;
import dev.minebahn.terrain.PaperTerrainOracle;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/** Generates the land along all roads around spawn, and lists places that are worth looking at, with a command to go there. */
final class Tour {

    private static final List<String> BIOMES = List.of("desert", "snowy", "savanna", "badlands", "taiga", "windswept", "forest", "meadow", "cherry");
    private static final int VILLAGE = 80;

    private record Spot(Road road, int at, double score) {}

    private final World world;
    private final PaperTerrainOracle oracle;
    private final ExecutorService pool;
    private final FeasibilityProbe.Say say;
    private final Map<String, Spot> best = new LinkedHashMap<>();
    /** What lies on the planned middle of the road, by block position. */
    private final Map<Long, Material> middle = new ConcurrentHashMap<>();
    /** The height of a player standing there. */
    private final Map<Long, Integer> standing = new ConcurrentHashMap<>();
    private List<Node> villages;

    Tour(World world, PaperTerrainOracle oracle, ExecutorService pool, FeasibilityProbe.Say say) {
        this.world = world;
        this.oracle = oracle;
        this.pool = pool;
        this.say = say;
    }

    void run(int radius) throws Exception {
        int cx = world.getSpawnLocation().getBlockX(), cz = world.getSpawnLocation().getBlockZ();
        NetworkPlanner planner = new NetworkPlanner(oracle, Settings.DEFAULT);
        villages = planner.villagesIn(cx - radius - 500, cz - radius - 500, cx + radius + 500, cz + radius + 500);
        List<Road> roads = RoadMap.plan(planner, cx, cz, radius, pool);
        say.say("tour: %d roads within %d blocks of spawn %d %d", roads.size(), radius, cx, cz);
        generate(roads);

        villages.stream().filter(v -> Math.max(Math.abs(v.x() - cx), Math.abs(v.z() - cz)) < radius)
            .max(Comparator.comparingInt((Node v) -> planner.links(v).size()).thenComparing(v -> -far(v.x(), v.z(), cx, cz)))
            .ifPresent(v -> {
                Point from = roads.stream().flatMap(r -> r.points().stream()).filter(p -> p.kind() == Kind.ROAD && far(p.x(), p.z(), v.x(), v.z()) > 60)
                    .min(Comparator.comparingDouble(p -> far(p.x(), p.z(), v.x(), v.z()))).orElseThrow();
                say.say("tour: village with %d links | %s", planner.links(v).size(), jump(from, v.x(), from.y(), v.z()));
            });
        for (Road road : roads) {
            List<Point> p = road.points();
            forks(road, roads);
            if (road.link() != null) {
                exit(planner, road, road.link().a(), false);
                exit(planner, road, road.link().b(), true);
            }
            for (int i = 12; i < p.size() - 12; i++) {
                Point q = p.get(i);
                if (q.kind() != Kind.ROAD || nearVillage(q)) continue;
                double near = -far(q.x(), q.z(), cx, cz);
                Kind next = p.get(i + 1).kind();
                if (next != Kind.ROAD) offer("road stops at " + next.name().toLowerCase(Locale.ROOT), road, i, near);
                if (p.subList(i - 8, i + 9).stream().anyMatch(o -> o.kind() != Kind.ROAD)) continue;
                offer("tallest climb over 16 points", road, i, Math.abs(p.get(i + 8).y() - p.get(i - 8).y()));
                offer("deepest cut", road, i, q.ground() - q.y());
                offer("highest fill", road, i, q.y() - q.ground());
                String biome = oracle.biome((int) q.x(), q.ground(), (int) q.z());
                for (String b : BIOMES) if (biome.contains(b)) offer("biome " + b, road, i, near);
                int planks = 0;
                for (int k = i - 8; k <= i + 8; k++) {
                    Material m = middle.get(key(p.get(k)));
                    if (m != null && (Tag.PLANKS.isTagged(m) || Tag.WOODEN_SLABS.isTagged(m) || Tag.WOODEN_STAIRS.isTagged(m))) planks++;
                }
                if (planks > 0) offer("longest plank deck", road, i, planks);
            }
        }
        best.forEach((what, spot) -> {
            List<Point> p = spot.road.points();
            Point q = p.get(spot.at), from = p.get(Math.max(0, spot.at - 9));
            say.say("tour: %s (%.0f) | %s | planned y %.1f, land %d | %s", what, spot.score,
                oracle.biome((int) q.x(), q.ground(), (int) q.z()), q.y(), q.ground(),
                jump(from, q.x(), q.y(), q.z()));
        });
    }

    private String jump(Point from, double x, double y, double z) {
        return String.format(Locale.ROOT, "/tp @s %.1f %d %.1f facing %.1f %.1f %.1f",
            from.x(), standing.getOrDefault(key(from), (int) Math.ceil(from.y()) + 1), from.z(), x, y + 1, z);
    }

    /** How sharply a road turns where it leaves a village street. */
    private void exit(NetworkPlanner planner, Road road, Node village, boolean atEnd) {
        List<Point> p = road.points();
        if (p.size() < 40) return;
        Point start = p.get(atEnd ? p.size() - 1 : 0), next = p.get(atEnd ? p.size() - 6 : 5);
        for (var end : planner.layout(village).streetEnds()) {
            if (far(end.pos().x() + 0.5, end.pos().z() + 0.5, start.x(), start.z()) > 0.1) continue;
            double dx = next.x() - start.x(), dz = next.z() - start.z();
            double angle = Math.toDegrees(Math.acos(Math.clamp((dx * end.dirX() + dz * end.dirZ()) / Math.sqrt(dx * dx + dz * dz), -1, 1)));
            offer("sharpest turn at a village", road, atEnd ? p.size() - 4 : 3, angle);
        }
    }

    /** A road that starts in the middle of another road. */
    private void forks(Road road, List<Road> roads) {
        for (int end : new int[]{0, road.points().size() - 1}) {
            Point p = road.points().get(end);
            if (p.kind() != Kind.ROAD || nearVillage(p)) continue;
            for (Road other : roads) {
                if (other == road) continue;
                List<Point> o = other.points();
                for (int i = 12; i < o.size() - 12; i++) {
                    if (far(o.get(i).x(), o.get(i).z(), p.x(), p.z()) < 5) {
                        offer("fork", other, i, -far(p.x(), p.z(), world.getSpawnLocation().getX(), world.getSpawnLocation().getZ()));
                        break;
                    }
                }
            }
        }
    }

    private void offer(String what, Road road, int at, double score) {
        Spot old = best.get(what);
        if (old == null || score > old.score) best.put(what, new Spot(road, at, score));
    }

    private boolean nearVillage(Point p) {
        return villages.stream().anyMatch(v -> far(v.x(), v.z(), p.x(), p.z()) < VILLAGE);
    }

    private static double far(double x, double z, double toX, double toZ) {
        return Math.sqrt((x - toX) * (x - toX) + (z - toZ) * (z - toZ));
    }

    private static long key(Point p) {
        return (long) (int) Math.floor(p.x()) << 32 | (int) Math.floor(p.z()) & 0xffffffffL;
    }

    private void generate(List<Road> roads) throws Exception {
        long t = System.nanoTime();
        Map<Long, List<Point>> byChunk = new LinkedHashMap<>();
        for (Road road : roads) for (Point p : road.points()) {
            int x = (int) Math.floor(p.x()) >> 4, z = (int) Math.floor(p.z()) >> 4;
            byChunk.computeIfAbsent((long) x << 32 | z & 0xffffffffL, k -> new ArrayList<>()).add(p);
        }
        Set<Long> chunks = new HashSet<>(byChunk.keySet());
        List<CompletableFuture<?>> all = new ArrayList<>();
        for (long c : chunks) {
            all.add(world.getChunkAtAsync((int) (c >> 32), (int) c, true).thenAccept(chunk -> {
                ChunkSnapshot blocks = chunk.getChunkSnapshot(false, false, false);
                for (Point p : byChunk.get(c)) {
                    if (p.kind() != Kind.ROAD) continue;
                    int x = (int) Math.floor(p.x()) & 15, z = (int) Math.floor(p.z()) & 15, y = (int) Math.round(p.y()) + 2;
                    while (y > p.y() - 4 && blocks.getBlockType(x, y, z).isAir()) y--;
                    middle.put(key(p), blocks.getBlockType(x, y, z));
                    standing.put(key(p), y + 1);
                }
            }));
        }
        CompletableFuture.allOf(all.toArray(CompletableFuture[]::new)).get(400, TimeUnit.SECONDS);
        say.say("tour: %d chunks along the roads generated in %.0f s", chunks.size(), (System.nanoTime() - t) / 1e9);
    }
}
