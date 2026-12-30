package dev.minebahn.probe;

import dev.minebahn.map.RoadMap;
import dev.minebahn.plan.Marker;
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

    /** @param from the point to stand at while looking at {@code at} */
    private record Spot(Road road, int at, int from, double score) {}

    private final World world;
    private final PaperTerrainOracle oracle;
    private final ExecutorService pool;
    private final FeasibilityProbe.Say say;
    private final Map<String, Spot> best = new LinkedHashMap<>();
    /** What lies on the planned middle of the road, by block position. */
    private final Map<Long, Material> middle = new ConcurrentHashMap<>();
    /** The height of a player standing there. */
    private final Map<Long, Integer> standing = new ConcurrentHashMap<>();
    /** The land around markers. */
    private final Map<Long, ChunkSnapshot> markerLand = new ConcurrentHashMap<>();
    /** The best view for each kind of marker: a score and a command. */
    private final Map<String, Map.Entry<Double, String>> views = new LinkedHashMap<>();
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
        // Jungles, swamps and wide water are rare, so markers are looked for further away, without generating the roads there.
        List<Road> distant = new ArrayList<>(RoadMap.plan(planner, cx, cz, 2 * radius, pool));
        distant.removeAll(roads);
        generate(roads, distant);
        distant.forEach(road -> markers(road, cx, cz));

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
            water(planner, road, cx, cz);
            markers(road, cx, cz);
            if (road.link() != null) {
                exit(planner, road, road.link().a(), false);
                exit(planner, road, road.link().b(), true);
            }
            for (int i = 12; i < p.size() - 12; i++) {
                Point q = p.get(i);
                if (q.kind() != Kind.ROAD || nearVillage(q)) continue;
                double near = -far(q.x(), q.z(), cx, cz);
                Kind next = p.get(i + 1).kind();
                if (next == Kind.ICE || next == Kind.GAP) offer("road stops at " + next.name().toLowerCase(Locale.ROOT), road, i, near);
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
        views.forEach((what, view) -> say.say("tour: %s (%.0f) | %s", what, view.getKey(), view.getValue()));
        best.forEach((what, spot) -> {
            List<Point> p = spot.road.points();
            Point q = p.get(spot.at), from = p.get(spot.from);
            if (spot.at == spot.from) { // a dock without a road before it: look out over the water
                Road.Dock dock = spot.road.docks().stream().filter(d -> d.x() == from.x() && d.z() == from.z()).findFirst().orElseThrow();
                q = new Point(q.x() + 12 * dock.dirX(), q.z() + 12 * dock.dirZ(), q.ground(), q.y(), q.kind());
            }
            say.say("tour: %s (%.0f) | %s | planned y %.1f, land %d | %s", what, spot.score,
                oracle.biome((int) q.x(), q.ground(), (int) q.z()), q.y(), q.ground(),
                jump(from, q.x(), q.y(), q.z()));
        });
    }

    private void water(NetworkPlanner planner, Road road, int cx, int cz) {
        List<Point> p = road.points();
        for (Road.Section s : road.sections()) {
            if (s.kind() != Kind.FORD || s.from() < 6) continue;
            int middle = (s.from() + s.to()) / 2;
            offer("widest ford", road, middle, s.from() - 5, s.to() - s.from() + 1);
            offer("nearest ford", road, middle, s.from() - 5, -far(p.get(middle).x(), p.get(middle).z(), cx, cz));
        }
        for (Road.Dock dock : road.docks()) {
            for (int i = 0; i < p.size(); i++) {
                if (p.get(i).x() != dock.x() || p.get(i).z() != dock.z()) continue;
                boolean waterAfter = i == p.size() - 1 || p.get(i + 1).kind() == Kind.FERRY;
                int from = i, back = waterAfter ? -1 : 1;
                while (Math.abs(from - i) < 7 && from + back >= 0 && from + back < p.size() && p.get(from + back).kind() == Kind.ROAD) from += back;
                double near = -far(dock.x(), dock.z(), cx, cz);
                List<Node> served = road.link() == null ? List.of(road.village()) : List.of(road.link().a(), road.link().b());
                if (served.stream().flatMap(v -> planner.layout(v).streetEnds().stream())
                    .anyMatch(e -> far(e.pos().x() + 0.5, e.pos().z() + 0.5, dock.x(), dock.z()) < 0.1)) {
                    offer("dock at a village street", road, i, i, near);
                } else if (Math.abs(from - i) >= 4) {
                    // 3 x n columns make a plain pier; the other shapes have a wider end.
                    boolean plain = dock.pier().cells().stream().filter(c -> c.part() == dev.minebahn.plan.Pier.Part.BOLLARD).mapToInt(c -> c.x() + c.z()).summaryStatistics()
                        instanceof java.util.IntSummaryStatistics b && b.getMax() - b.getMin() <= 2;
                    offer(road.link() == null ? "village dock" : plain ? "ferry dock, straight" : "ferry dock, with a wider end", road, i, from, near);
                }
            }
        }
    }

    /** Views along a road to the marker at its end, and from a marker to the next. */
    private void markers(Road road, int cx, int cz) {
        List<Marker> all = road.markers();
        for (int i = 0; i < all.size(); i++) {
            Marker m = all.get(i);
            String biome = m.biome().substring(m.biome().indexOf(':') + 1);
            String kind = m.type() != Marker.Type.BEACON ? biome.contains("jungle") ? "jungle" : biome.contains("mangrove") ? "mangrove" : "swamp"
                : biome.contains("frozen") || biome.contains("ice") || biome.contains("snowy") ? "ice" : "sea";
            int[] lamp = lamp(m);
            double near = -far(m.x(), m.z(), cx, cz);
            if (lamp == null) {
                say.say("tour: no marker found for %s", m);
                continue;
            }
            for (Road.Section s : road.sections()) {
                List<Marker> own = Road.built(s.kind()) ? List.of() : road.markers(s);
                if (own.isEmpty()) continue;
                for (int side : new int[]{-1, 1}) {
                    int end = side < 0 ? s.from() - 1 : s.to() + 1, from = end;
                    if (end < 0 || end >= road.points().size() || road.points().get(end).kind() != Kind.ROAD || !m.equals(side < 0 ? own.getFirst() : own.getLast())) continue;
                    while (Math.abs(from - end) < 4 && from + side >= 0 && from + side < road.points().size() && road.points().get(from + side).kind() == Kind.ROAD) from += side;
                    if (from != end) view("end of the road, " + kind, near, jump(road.points().get(from), lamp[0] + 0.5, lamp[1], lamp[2] + 0.5));
                }
            }
            Marker after = i + 1 < all.size() ? all.get(i + 1) : null;
            boolean together = after != null && road.sections().stream().anyMatch(s -> !Road.built(s.kind()) && road.markers(s).containsAll(List.of(m, after)));
            int[] next = together ? lamp(after) : null, stand = next == null ? null : stand(m, lamp);
            if (stand != null && far(lamp[0], lamp[2], next[0], next[2]) < 200) {
                view("next marker, " + kind, near, String.format(Locale.ROOT, "/tp @s %.1f %d %.1f facing %.1f %.1f %.1f",
                    stand[0] + 0.5, stand[1], stand[2] + 0.5, next[0] + 0.5, next[1] + 0.5, next[2] + 0.5));
            }
        }
    }

    private void view(String what, double score, String command) {
        views.merge(what, Map.entry(score, command), (a, b) -> b.getKey() > a.getKey() ? b : a);
    }

    private Material type(int x, int y, int z) {
        ChunkSnapshot chunk = markerLand.get((long) (x >> 4) << 32 | (z >> 4) & 0xffffffffL);
        return chunk == null ? Material.AIR : chunk.getBlockType(x & 15, y, z & 15);
    }

    private int[] lamp(Marker m) {
        // Usually exactly where it was planned, but above a ravine it stands elsewhere in the same chunk.
        int[] best = null;
        for (int x = m.x() & ~15, toX = x + 16; x < toX; x++) for (int z = m.z() & ~15, toZ = z + 16; z < toZ; z++) for (int y = 250; y > 20; y--) {
            Material block = type(x, y, z);
            if ((block == Material.LANTERN || block == Material.CAMPFIRE) && (best == null || far(x, z, m.x(), m.z()) < far(best[0], best[2], m.x(), m.z()))) best = new int[]{x, y, z};
        }
        return best;
    }

    /** A free place beside a marker: on the raft, or on the ground in the clearing. */
    private int[] stand(Marker m, int[] lamp) {
        int reach = m.type() == Marker.Type.BEACON ? 1 : 2;
        for (int y = lamp[1] - 2; y > lamp[1] - 8; y--) for (int dx : new int[]{reach, -reach}) for (int dz : new int[]{1, -1, 0}) {
            int x = lamp[0] + dx, z = lamp[2] + dz;
            if (x >> 4 != m.x() >> 4 || z >> 4 != m.z() >> 4) continue;
            if (type(x, y - 1, z).isSolid() && !type(x, y, z).isSolid() && !type(x, y + 1, z).isSolid() && type(x, y, z) != Material.WATER) return new int[]{x, y, z};
        }
        return null;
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
        offer(what, road, at, Math.max(0, at - 9), score);
    }

    private void offer(String what, Road road, int at, int from, double score) {
        Spot old = best.get(what);
        if (old == null || score > old.score) best.put(what, new Spot(road, at, from, score));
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

    private void generate(List<Road> roads, List<Road> distant) throws Exception {
        long t = System.nanoTime();
        Map<Long, List<Point>> byChunk = new LinkedHashMap<>();
        for (Road road : roads) for (Point p : road.points()) {
            int x = (int) Math.floor(p.x()) >> 4, z = (int) Math.floor(p.z()) >> 4;
            byChunk.computeIfAbsent((long) x << 32 | z & 0xffffffffL, k -> new ArrayList<>()).add(p);
        }
        for (Road road : distant) for (Road.Section s : road.sections()) for (int end : new int[]{s.from(), s.to()}) {
            Point p = road.points().get(end);
            if (s.kind() == Kind.ROAD && road.markers().stream().anyMatch(m -> far(m.x(), m.z(), p.x(), p.z()) < 150)) {
                byChunk.computeIfAbsent((long) ((int) Math.floor(p.x()) >> 4) << 32 | ((int) Math.floor(p.z()) >> 4) & 0xffffffffL, k -> new ArrayList<>()).add(p);
            }
        }
        Set<Long> chunks = new HashSet<>(byChunk.keySet()), marked = new HashSet<>();
        java.util.stream.Stream.concat(roads.stream(), distant.stream()).forEach(r -> r.markers().forEach(m -> marked.add((long) (m.x() >> 4) << 32 | (m.z() >> 4) & 0xffffffffL)));
        chunks.addAll(marked);
        List<CompletableFuture<?>> all = new ArrayList<>();
        for (long c : chunks) {
            all.add(world.getChunkAtAsync((int) (c >> 32), (int) c, true).thenAccept(chunk -> {
                ChunkSnapshot blocks = chunk.getChunkSnapshot(false, false, false);
                if (marked.contains(c)) markerLand.put(c, blocks);
                for (Point p : byChunk.getOrDefault(c, List.of())) {
                    if (p.kind() != Kind.ROAD && p.kind() != Kind.FORD) continue;
                    int x = (int) Math.floor(p.x()) & 15, z = (int) Math.floor(p.z()) & 15, y = (int) Math.round(p.y()) + 2;
                    while (y > p.y() - 4 && !blocks.getBlockType(x, y, z).isSolid()) y--;
                    middle.put(key(p), blocks.getBlockType(x, y, z));
                    standing.put(key(p), y + 1);
                }
            }));
        }
        CompletableFuture.allOf(all.toArray(CompletableFuture[]::new)).get(400, TimeUnit.SECONDS);
        say.say("tour: %d chunks along the roads generated in %.0f s", chunks.size(), (System.nanoTime() - t) / 1e9);
    }
}
