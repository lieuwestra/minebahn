package dev.minebahn.probe;

import dev.minebahn.plan.NetworkPlanner;
import dev.minebahn.plan.Road;
import dev.minebahn.plan.Settings;
import dev.minebahn.terrain.PaperTerrainOracle;
import dev.minebahn.terrain.TerrainOracle.Box;
import dev.minebahn.terrain.TerrainOracle.Village;
import org.bukkit.Material;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Slab;
import org.bukkit.block.data.type.Stairs;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/** Compares generated land with roads to the plan, to the same land without roads, and to land generated in another order. */
final class RoadCheck {

    interface Say {
        void say(String format, Object... args);
    }

    /** Highest step a player takes without jumping. */
    private static final double STEP = 0.6;
    private static final int BESIDE = 9;

    private record Spot(int x, int z) {}

    private record Middle(Spot spot, int height, int ground) {}

    private final PaperTerrainOracle oracle;
    private final List<Road> roads;
    private final List<Village> villages;
    private final List<Box> houses;
    private final Blocks plain, road, back;
    private final Say out;

    RoadCheck(PaperTerrainOracle oracle, NetworkPlanner planner, List<Road> roads, Blocks plain, Blocks road, Blocks back, Say out) {
        this.oracle = oracle;
        this.roads = roads;
        this.plain = plain;
        this.road = road;
        this.back = back;
        this.out = out;
        villages = roads.stream().flatMap(r -> r.link() == null ? Stream.of(r.village()) : Stream.of(r.link().a(), r.link().b()))
            .distinct().map(planner::layout).toList();
        houses = villages.stream().flatMap(v -> v.pieces().stream()).toList();
    }

    void run() {
        List<List<Middle>> sections = sections();
        villages();
        land(sections);
        high(sections);
        walk(sections);
    }

    /** The blocks along the middle of every road section inside the generated square, in order. */
    private List<List<Middle>> sections() {
        List<List<Middle>> all = new ArrayList<>();
        for (Road r : roads) {
            List<Middle> now = new ArrayList<>();
            for (int i = 1; i < r.points().size(); i++) {
                Road.Point p = r.points().get(i - 1), q = r.points().get(i);
                boolean here = p.kind() == Road.Kind.ROAD && q.kind() == Road.Kind.ROAD;
                for (int k = 0; k < 8 && here; k++) {
                    double t = (k + 0.5) / 8;
                    Spot spot = new Spot((int) Math.floor(p.x() + (q.x() - p.x()) * t), (int) Math.floor(p.z() + (q.z() - p.z()) * t));
                    if (!road.contains(spot.x, spot.z, 16)) {
                        here = false;
                    } else if (now.isEmpty() || !now.getLast().spot.equals(spot)) {
                        now.add(new Middle(spot, r.heights().at(i, t), p.ground()));
                    }
                }
                if (!here || i == r.points().size() - 1) {
                    if (now.size() > 3) all.add(now);
                    now = new ArrayList<>();
                }
            }
        }
        return all;
    }

    private boolean inVillage(int x, int z) {
        return houses.stream().anyMatch(h -> x >= h.minX() && x <= h.maxX() && z >= h.minZ() && z <= h.maxZ());
    }

    private static List<String> stack(Blocks blocks, Spot at, int from, int to) {
        List<String> names = new ArrayList<>();
        for (int y = from; y >= to; y--) names.add(blocks.type(at.x, y, at.z).name());
        return names;
    }

    private static boolean trunkOn(Blocks blocks, Spot at, int y) {
        return org.bukkit.Tag.LOGS.isTagged(blocks.type(at.x, y + 1, at.z));
    }

    /** Blocks that are not used for roads; dirt and stone can be either, but are never the top of a finished road. */
    private static boolean natural(Material m) {
        return soil(m) || m == Material.SAND || m == Material.RED_SAND || m == Material.STONE || m == Material.SNOW_BLOCK;
    }

    /** Trunks left hanging above ground that was dug away. */
    private boolean undermined(Spot c, int y) {
        for (int k = y + 1; k <= y + 14; k++) {
            if (org.bukkit.Tag.LOGS.isTagged(road.type(c.x, k, c.z))) return k > y + 1 && plain.land(c.x, c.z) == k - 1;
        }
        return false;
    }

    private static boolean soil(Material m) {
        return m == Material.DIRT || m == Material.GRASS_BLOCK || m == Material.PODZOL;
    }

    /** How well the land around village houses was predicted, with and without the way the game reshapes it. */
    private void villages() {
        for (var village : villages) {
            int n = 0;
            long simpleTime = 0, shapedTime = 0;
            int[] simple = new int[4], shaped = new int[4];
            Box b = village.bounds();
            for (int x = b.minX() - 12; x <= b.maxX() + 12; x += 5) for (int z = b.minZ() - 12; z <= b.maxZ() + 12; z += 5) {
                if (!plain.contains(x, z, 16) || inVillage(x, z)) continue;
                int real = plain.land(x, z);
                n++;
                long t = System.nanoTime();
                simple[Math.min(3, Math.abs(real - oracle.column(x, z).groundY()))]++;
                simpleTime += System.nanoTime() - t;
                t = System.nanoTime();
                shaped[Math.min(3, Math.abs(real - oracle.column(x, z, village).groundY()))]++;
                shapedTime += System.nanoTime() - t;
            }
            if (n > 0) out.say("roads: land around %s: %d places; off by 0 | 1 | 2 | more blocks: simple %s, reshaped %s; time each %d and %d us", village.type(), n,
                java.util.Arrays.toString(simple), java.util.Arrays.toString(shaped), simpleTime / n / 1000, shapedTime / n / 1000);
        }
    }

    private void land(List<List<Middle>> sections) {
        Map<Spot, Middle> middle = new HashMap<>();
        Set<Spot> beside = new HashSet<>();
        sections.forEach(s -> s.forEach(m -> middle.putIfAbsent(m.spot, m)));
        middle.keySet().forEach(c -> {
            for (int dx = -BESIDE; dx <= BESIDE; dx++) for (int dz = -BESIDE; dz <= BESIDE; dz++) beside.add(new Spot(c.x + dx, c.z + dz));
        });
        int changed = 0, differs = 0, treeDiffers = 0, snowDiffers = 0, inHouse = 0, inExcluded = 0, drained = 0, hanging = 0, exposed = 0, floating = 0, floatingBefore = 0;
        Map<String, Integer> blocks = new TreeMap<>();
        for (Spot c : beside) {
            if (!road.contains(c.x, c.z, 16)) continue;
            int y = road.land(c.x, c.z), was = plain.land(c.x, c.z), other = back.land(c.x, c.z);
            boolean same = y == was && road.type(c.x, y, c.z) == plain.type(c.x, was, c.z);
            floating += road.floatingLog(c.x, c.z) ? 1 : 0;
            floatingBefore += plain.floatingLog(c.x, c.z) ? 1 : 0;
            if (same) continue;
            changed++;
            if (undermined(c, y)) hanging++;
            blocks.merge(road.type(c.x, y, c.z).name(), 1, Integer::sum);
            // Vanilla itself leaves dirt or grass under trees depending on the order.
            if (y == was && y == other && soil(road.type(c.x, y, c.z)) && soil(back.type(c.x, y, c.z)) && soil(plain.type(c.x, y, c.z))) continue;
            // Vanilla places some trees differently depending on the order. A trunk beside the road keeps its ground.
            Material now = road.type(c.x, y, c.z), then = back.type(c.x, other, c.z);
            boolean built = !natural(now) || !natural(then);
            if (!built && y == other && now == then) {
                if (!road.data(c.x, y, c.z).equals(back.data(c.x, other, c.z))) snowDiffers++;
            } else if (!built && y == other && soil(now) && soil(then)) {
                treeDiffers++; // there was a tree here in one of the two
            } else if (!built && (trunkOn(road, c, y) || trunkOn(back, c, other))) {
                treeDiffers++;
            } else if (y != other || !road.data(c.x, y, c.z).equals(back.data(c.x, other, c.z))) {
                if (differs++ < 5) {
                    int near = middle.keySet().stream().mapToInt(m -> (m.x - c.x) * (m.x - c.x) + (m.z - c.z) * (m.z - c.z)).min().orElse(0);
                    int from = Math.max(was, Math.max(y, other)) + 6, to = Math.min(was, Math.min(y, other)) - 2;
                    out.say("roads:   %.1f from the middle, downwards from %d: %s | reverse %s | without %s", Math.sqrt(near), from,
                        stack(road, c, from, to), stack(back, c, from, to), stack(plain, c, from, to));
                    out.say("roads: differs at %d %d: %s at %d, reverse %s at %d, before %s at %d", c.x, c.z, road.type(c.x, y, c.z), y, back.type(c.x, other, c.z), other, plain.type(c.x, was, c.z), was);
                }
            }
            if (inVillage(c.x, c.z) && inHouse++ < 5) out.say("roads: village piece changed at %d %d: %s at %d, before %s at %d", c.x, c.z, road.type(c.x, y, c.z), y, plain.type(c.x, was, c.z), was);
            if (Settings.DEFAULT.excludedBiomes().contains(oracle.biome(c.x, y, c.z))) inExcluded++;
            if (plain.water(c.x, was + 1, c.z) && !road.water(c.x, was + 1, c.z)) drained++;
            for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                if (y < was && road.contains(c.x + d[0], c.z + d[1], 16) && road.water(c.x + d[0], y + 1, c.z + d[1])) { exposed++; break; }
            }
        }
        int asPlanned = 0, inStreet = 0, covered = 0;
        int[] cut = new int[5], fill = new int[5];
        Map<String, Integer> wrong = new TreeMap<>();
        for (Middle m : middle.values()) {
            int x = m.spot.x, z = m.spot.z, y = Math.floorDiv(m.height, 2), top = y + (m.height & 1), was = plain.land(x, z);
            if (inVillage(x, z)) { inStreet++; continue; }
            int work = y - was;
            int[] list = work < 0 ? cut : fill;
            list[Math.abs(work) == 0 ? 0 : Math.abs(work) <= 2 ? 1 : Math.abs(work) <= 6 ? 2 : Math.abs(work) <= 12 ? 3 : 4]++;
            // Another road may be closer and one step higher or lower, so allow one block.
            boolean ok = false;
            for (int k = -1; k <= 1; k++) ok |= road.type(x, top + k, z).isSolid() && road.type(x, top + k + 1, z).isAir();
            if (ok) asPlanned++; else {
                wrong.merge(road.type(x, top, z) + " below " + road.type(x, top + 1, z), 1, Integer::sum);
                if (wrong.size() < 6) out.say("roads: not as planned at %d %d: want %d, land was %d, now %d", x, z, top, was, road.land(x, z));
            }
            for (int h = 2; h <= 4; h++) if (!road.type(x, top + h, z).isAir()) { covered++; break; }
        }
        out.say("roads: middle line: %d blocks, %d as planned, %d inside the village itself, rest %s; headroom blocked %d", middle.size(), asPlanned, inStreet, wrong, covered);
        out.say("roads: blocks dug 0 | 1-2 | 3-6 | 7-12 | more: %s, filled: %s", java.util.Arrays.toString(cut), java.util.Arrays.toString(fill));
        out.say("roads: %d columns changed %s", changed, blocks);
        out.say("roads: different in reverse order %d (and %d beside the road under a tree, %d in snow), in a village piece %d, in jungle or swamp %d, water columns filled %d, pond sides opened %d, trees left hanging %d, trunks on nothing %d (without roads %d)",
            differs, treeDiffers, snowDiffers, inHouse, inExcluded, drained, exposed, hanging, floating, floatingBefore);
    }

    /** What carries the road high above the land: planks where it is almost level, stone where it is steep (decision D20). */
    private void high(List<List<Middle>> sections) {
        int planks = 0, steepPlanks = 0, stone = 0, gentleStone = 0;
        for (List<Middle> s : sections) {
            for (int i = 0; i < s.size(); i++) {
                Middle m = s.get(i);
                int x = m.spot.x, z = m.spot.z, y = Math.floorDiv(m.height, 2);
                if (inVillage(x, z) || plain.land(x, z) >= y - 6) continue;
                int rise = Math.abs(s.get(Math.min(s.size() - 1, i + 6)).height - s.get(Math.max(0, i - 6)).height);
                Material top = road.type(x, y, z);
                if (org.bukkit.Tag.PLANKS.isTagged(top) || org.bukkit.Tag.WOODEN_STAIRS.isTagged(top)) {
                    planks++;
                    if (rise > 8 || org.bukkit.Tag.WOODEN_STAIRS.isTagged(top)) steepPlanks++;
                } else {
                    stone++;
                    if (rise < 4) gentleStone++;
                }
            }
        }
        out.say("roads: more than 6 above the land: %d on planks (%d of them steep), %d on stone (%d of them almost level)", planks, steepPlanks, stone, gentleStone);
    }

    // ---- can a player walk the road without jumping? ---------------------------------------------------

    /** Heights at which a player can step on or off this column on one side. */
    private double[] sideHeights(int x, int y, int z, int dx, int dz) {
        BlockData data = road.data(x, y, z);
        if (data instanceof Stairs stairs) {
            BlockFace face = stairs.getFacing();
            int along = face.getModX() * dx + face.getModZ() * dz;
            return along > 0 ? new double[]{y + 1} : along < 0 ? new double[]{y + 0.5} : new double[]{y + 0.5, y + 1};
        }
        double top = data instanceof Slab slab && slab.getType() == Slab.Type.BOTTOM ? 0.5 : data.getMaterial() == Material.DIRT_PATH ? 0.9375 : 1;
        return new double[]{y + top};
    }

    /** The block a player stands on near a height, or a very low number if there is none. */
    private int floor(int x, int z, int near) {
        for (int y : new int[]{near, near + 1, near - 1, near + 2, near - 2}) {
            if (road.type(x, y, z).isSolid() && !road.type(x, y + 1, z).isSolid() && !road.type(x, y + 2, z).isSolid()) return y;
        }
        return Integer.MIN_VALUE;
    }

    private void walk(List<List<Middle>> sections) {
        int steps = 0, breaks = 0, joins = 0, badJoins = 0;
        Map<Integer, Integer> streetOffset = new TreeMap<>();
        for (List<Middle> section : sections) {
            Map<Spot, Integer> lane = new HashMap<>();
            for (Middle m : section) {
                for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                    lane.putIfAbsent(new Spot(m.spot.x + dx, m.spot.z + dz), Math.floorDiv(m.height, 2) + (m.height & 1));
                }
            }
            Set<Spot> reached = new HashSet<>();
            Middle last = null;
            for (Middle m : section) {
                boolean street = inVillage(m.spot.x, m.spot.z);
                if (last != null && street != inVillage(last.spot.x, last.spot.z)) {
                    Middle in = street ? m : last, outside = street ? last : m;
                    int offset = Math.floorDiv(outside.height, 2) - plain.land(in.spot.x, in.spot.z);
                    streetOffset.merge(offset, 1, Integer::sum);
                    joins++;
                    if (Math.abs(offset) > 1) { badJoins++; out.say("roads: joins a street %d too high at %d %d", offset, in.spot.x, in.spot.z); }
                }
                if (!street) {
                    steps++;
                    if (!reached.contains(m.spot)) {
                        if (last != null && !inVillage(last.spot.x, last.spot.z) && breaks++ < 8) {
                            out.say("roads: no walking on from %d %d (%.1f) to %d %d (%.1f)", last.spot.x, last.spot.z, last.height / 2.0, m.spot.x, m.spot.z, m.height / 2.0);
                            for (Spot c : List.of(last.spot, m.spot)) out.say("roads:   at %d %d the land is at %d: %s, above it %s, %s; without roads %s at %d", c.x, c.z, road.land(c.x, c.z), road.data(c.x, road.land(c.x, c.z), c.z).getAsString(),
                                road.type(c.x, road.land(c.x, c.z) + 1, c.z), road.type(c.x, road.land(c.x, c.z) + 2, c.z), plain.type(c.x, plain.land(c.x, c.z), c.z), plain.land(c.x, c.z));
                        }
                        reach(m.spot, lane, reached);
                    }
                }
                last = m;
            }
        }
        out.say("roads: walk test: %d sections, %d blocks, %d places where a player must jump or cannot pass", sections.size(), steps, breaks);
        out.say("roads: %d joins with a village street, height of the road above the street %s, more than a block off: %d", joins, streetOffset, badJoins);
    }

    /** Everything that can be walked to from here and back, staying on the lane. */
    private void reach(Spot from, Map<Spot, Integer> lane, Set<Spot> reached) {
        Deque<Spot> open = new ArrayDeque<>(List.of(from));
        reached.add(from);
        while (!open.isEmpty()) {
            Spot at = open.poll();
            int y = floor(at.x, at.z, lane.get(at));
            for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                Spot next = new Spot(at.x + d[0], at.z + d[1]);
                if (!lane.containsKey(next) || reached.contains(next) || inVillage(next.x, next.z)) continue;
                int nextY = floor(next.x, next.z, lane.get(next));
                if (y == Integer.MIN_VALUE || nextY == Integer.MIN_VALUE) continue;
                boolean step = false;
                for (double p : sideHeights(at.x, y, at.z, d[0], d[1])) for (double q : sideHeights(next.x, nextY, next.z, -d[0], -d[1])) step |= Math.abs(p - q) <= STEP;
                if (step) {
                    reached.add(next);
                    open.add(next);
                }
            }
        }
    }
}
