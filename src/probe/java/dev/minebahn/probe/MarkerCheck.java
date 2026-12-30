package dev.minebahn.probe;

import dev.minebahn.plan.Marker;
import dev.minebahn.plan.Road;
import dev.minebahn.plan.Road.Kind;
import dev.minebahn.plan.Settings;
import dev.minebahn.terrain.PaperTerrainOracle;
import org.bukkit.Material;
import org.bukkit.Tag;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Finds the markers of decision D22 in generated land, and tests whether one can be seen from the other. */
final class MarkerCheck {

    /** The lantern or fire of a marker. */
    record Lamp(int x, int y, int z) {}

    /** Something to walk towards: a marker, or the place where a road stops. */
    private record Stop(double x, double y, double z, double eye, boolean lamp) {}

    private static final Set<Material> BLOCKS = Set.of(Material.LANTERN, Material.CAMPFIRE, Material.HAY_BLOCK, Material.IRON_CHAIN,
        Material.CHISELED_STONE_BRICKS, Material.MOSSY_COBBLESTONE, Material.COBBLESTONE, Material.MOSSY_COBBLESTONE_STAIRS, Material.PACKED_MUD, Material.SNOW_BLOCK);

    private final PaperTerrainOracle oracle;
    private final List<Road> roads;
    private final Blocks plain, road, back;
    private final RoadCheck.Say out;

    MarkerCheck(PaperTerrainOracle oracle, List<Road> roads, Blocks plain, Blocks road, Blocks back, RoadCheck.Say out) {
        this.oracle = oracle;
        this.roads = roads;
        this.plain = plain;
        this.road = road;
        this.back = back;
        this.out = out;
    }

    /** The lamp of a marker, which stands in the chunk of its wished place, or null. */
    static Lamp lamp(Blocks blocks, Marker marker) {
        Lamp best = null;
        int x0 = marker.x() & ~15, z0 = marker.z() & ~15;
        for (int x = x0; x < x0 + 16; x++) for (int z = z0; z < z0 + 16; z++) {
            int far = far(marker, x, z);
            if (best != null && far >= far(marker, best.x, best.z)) continue;
            int top = blocks.highest(x, z);
            for (int y = Math.min(318, top + 2); y > Math.max(-60, top - 40); y--) {
                Material m = blocks.type(x, y, z);
                if (m == Material.LANTERN || m == Material.CAMPFIRE) {
                    best = new Lamp(x, y, z);
                    break;
                }
            }
        }
        return best;
    }

    private static int far(Marker m, int x, int z) {
        return (x - m.x()) * (x - m.x()) + (z - m.z()) * (z - m.z());
    }

    void run() {
        Map<String, Integer> built = new TreeMap<>();
        Map<String, List<Double>> distances = new TreeMap<>();
        Map<String, int[]> seen = new TreeMap<>();
        int missing = 0, moved = 0, differs = 0, logs = 0, added = 0;
        List<Lamp> lamps = new ArrayList<>();
        for (Road r : roads) {
            for (Marker m : r.markers()) {
                if (!road.contains(m.x(), m.z(), 16)) continue;
                Lamp lamp = lamp(road, m), other = lamp(back, m);
                if (lamp == null) {
                    missing++;
                    out.say("roads: marker missing at %d %d: %s", m.x(), m.z(), m);
                    continue;
                }
                lamps.add(lamp);
                if (Math.abs(road.land(lamp.x, lamp.z) - m.ground()) > 6 && m.type() != Marker.Type.BEACON) out.say("roads: marker at a height of %d, planned %d", lamp.y, m.ground());
                built.merge(m.type().name().toLowerCase(java.util.Locale.ROOT) + " in " + m.biome().substring(10), 1, Integer::sum);
                out.say("roads: marker %s at %d %d %d, %.0f from the route, on %s", m.type(), lamp.x, lamp.y, lamp.z, Math.sqrt(far(m, lamp.x, lamp.z)), under(lamp));
                if (!lamp.equals(other)) {
                    moved++;
                    out.say("roads: marker at %s, in reverse order at %s", lamp, other);
                } else {
                    for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) for (int y = lamp.y - 6; y <= lamp.y; y++) {
                        int x = lamp.x + dx, z = lamp.z + dz;
                        Material a = road.type(x, y, z), b = back.type(x, y, z);
                        if (a != b && (BLOCKS.contains(a) || BLOCKS.contains(b))) differs++;
                    }
                }
                for (int dx = -7; dx <= 7; dx++) for (int dz = -7; dz <= 7; dz++) for (int y = lamp.y - 6; y <= lamp.y + 6; y++) {
                    if (Tag.LOGS.isTagged(plain.type(lamp.x + dx, y, lamp.z + dz)) && road.type(lamp.x + dx, y, lamp.z + dz).isAir()) logs++;
                    if (Tag.LOGS.isTagged(road.type(lamp.x + dx, y, lamp.z + dz)) && plain.type(lamp.x + dx, y, lamp.z + dz).isAir() && Math.abs(dx) + Math.abs(dz) > 1) added++;
                }
            }
            for (Road.Section s : r.sections()) {
                if (Road.built(s.kind())) continue;
                look(r, s, distances, seen);
                ends(r, s);
            }
        }
        views();
        if (built.isEmpty() && missing == 0) return;
        out.say("roads: markers built %s, missing %d, elsewhere in reverse order %d, blocks different %d, logs gone around them %d, new ones %d (trees differ in vanilla too); excluded land changed away from markers %d",
            built, missing, moved, differs, logs, added, untouched(lamps));
        seen.forEach((what, n) -> out.say("roads: view from one stop to the next, %s: %d looks, %d see it at once, %d after a step aside, %d only the smoke, distance %.0f on average, %.0f at most", what,
            n[0], n[1], n[2], n[3], distances.get(what).stream().mapToDouble(d -> d).average().orElse(0), distances.get(what).stream().mapToDouble(d -> d).max().orElse(0)));
    }

    /** How often a lamp at the height of a marker could be seen from a number of blocks earlier on the route, for every place on it. */
    private void views() {
        int[] distances = {8, 12, 16, 20, 24, 32, 40, 48, 64};
        Map<String, int[][]> all = new TreeMap<>();
        int[] tall = new int[6];
        int looks = 0;
        for (Road r : roads) for (int i = 0; i < r.points().size(); i++) {
            Road.Point p = r.points().get(i);
            if (p.kind() != Kind.GAP || !road.contains((int) Math.floor(p.x()), (int) Math.floor(p.z()), 16)) continue;
            Stop to = virtual(p);
            for (int k = 0; k < distances.length && i - distances[k] / 4 >= 0; k++) {
                Road.Point q = r.points().get(i - distances[k] / 4);
                if (q.kind() != Kind.GAP || !road.contains((int) Math.floor(q.x()), (int) Math.floor(q.z()), 16)) continue;
                int[] n = all.computeIfAbsent(oracle.biome((int) p.x(), p.ground(), (int) p.z()).substring(10), b -> new int[distances.length][2])[k];
                n[0]++;
                if (sees(virtual(q), to, 4)) n[1]++;
            }
            // Would a taller or shorter marker be easier to see?
            if (i >= 4 && r.points().get(i - 4).kind() == Kind.GAP && road.contains((int) Math.floor(r.points().get(i - 4).x()), (int) Math.floor(r.points().get(i - 4).z()), 16)) {
                for (int k = 0; k < tall.length; k++) if (sees(virtual(r.points().get(i - 4)), new Stop(to.x, to.y - 4 + 3 + k, to.z, to.eye, true), 4)) tall[k]++;
                looks++;
            }
        }
        if (looks > 0) out.say("roads: possible view over 16 blocks with a lamp 3 to 8 blocks high: %s of %d", java.util.Arrays.toString(tall), looks);
        all.forEach((biome, n) -> {
            StringBuilder line = new StringBuilder();
            for (int k = 0; k < distances.length; k++) if (n[k][0] > 0) line.append(" %d blocks %.0f%% of %d,".formatted(distances[k], 100.0 * n[k][1] / n[k][0], n[k][0]));
            out.say("roads: possible view in %s:%s", biome, line);
        });
    }

    private Stop virtual(Road.Point p) {
        int x = (int) Math.floor(p.x()), z = (int) Math.floor(p.z()), y = road.land(x, z);
        while (road.water(x, y + 1, z)) y++;
        return new Stop(x + 0.5, y + 4.4, z + 0.5, y + 2.6, true);
    }

    private Material under(Lamp lamp) {
        int y = lamp.y - (road.type(lamp.x, lamp.y, lamp.z) == Material.CAMPFIRE ? 5 : 4);
        return road.type(lamp.x, y, lamp.z);
    }

    /** Looks both ways between neighbouring stops. */
    private void look(Road r, Road.Section s, Map<String, List<Double>> distances, Map<String, int[]> seen) {
        List<Stop> stops = new ArrayList<>();
        List<Marker> own = r.markers(s);
        for (Marker m : own) stops.add(road.contains(m.x(), m.z(), 16) ? stop(lamp(road, m)) : null);
        for (int i = 1; i < stops.size(); i++) {
            Stop a = stops.get(i - 1), b = stops.get(i);
            if (a == null || b == null) continue;
            String what = s.kind() == Kind.GAP ? own.get(Math.min(i - 1, own.size() - 1)).biome().substring(10) : s.kind().name().toLowerCase(java.util.Locale.ROOT);
            distances.computeIfAbsent(what, k -> new ArrayList<>()).add(Math.sqrt((a.x - b.x) * (a.x - b.x) + (a.z - b.z) * (a.z - b.z)));
            int[] n = seen.computeIfAbsent(what, k -> new int[4]);
            for (Stop[] pair : new Stop[][]{{a, b}, {b, a}}) {
                n[0]++;
                if (sees(pair[0], pair[1], 0)) n[1]++;
                else if (sees(pair[0], pair[1], 4)) n[2]++;
                else if (s.kind() != Kind.GAP && java.util.stream.IntStream.of(6, 12, 18).anyMatch(up ->
                    sees(pair[0], new Stop(pair[1].x, pair[1].y + up, pair[1].z, pair[1].eye, true), 4))) n[3]++;
            }
        }
    }

    /** The first and last marker must stand directly at the end of the road, in sight of players who come along it, and never on it. */
    private void ends(Road r, Road.Section s) {
        List<Marker> own = r.markers(s);
        for (boolean start : new boolean[]{true, false}) {
            int at = start ? s.from() - 1 : s.to() + 1, back = start ? -1 : 1;
            if (own.isEmpty() || at < 0 || at >= r.points().size() || !Road.built(r.points().get(at).kind())) continue;
            Road.Point end = r.points().get(at);
            Marker marker = start ? own.getFirst() : own.getLast();
            if (!road.contains(marker.x(), marker.z(), 16) || !road.contains((int) Math.floor(end.x()), (int) Math.floor(end.z()), 16)) continue;
            Lamp lamp = lamp(road, marker);
            if (lamp == null) continue;
            int seen = 0, looks = 0;
            for (int k = 1; k <= 6; k++) {
                int i = at + back * k;
                if (i < 0 || i >= r.points().size() || !Road.built(r.points().get(i).kind())) break;
                Stop from = end(r.points().get(i));
                if (from == null) break;
                looks++;
                if (sees(from, stop(lamp), 0)) seen++;
            }
            out.say("roads: marker at the end of a road, %s at %d %d %d: %.1f blocks from the end, %.1f higher than the road, foot %s, in sight from %d of %d places on the road", s.kind(),
                lamp.x, lamp.y, lamp.z, Math.hypot(lamp.x + 0.5 - end.x(), lamp.z + 0.5 - end.z()), stop(lamp).eye - 1.6 - end.y(), under(lamp), seen, looks);
        }
        for (Marker m : own) {
            Lamp lamp = road.contains(m.x(), m.z(), 16) ? lamp(road, m) : null;
            if (lamp == null) continue;
            double least = roads.stream().flatMap(o -> o.points().stream()).filter(p -> Road.built(p.kind()))
                .mapToDouble(p -> Math.hypot(lamp.x + 0.5 - p.x(), lamp.z + 0.5 - p.z())).min().orElse(99);
            boolean pier = roads.stream().flatMap(o -> o.docks().stream()).flatMap(d -> d.pier().cells().stream()).anyMatch(c -> Math.max(Math.abs(c.x() - lamp.x), Math.abs(c.z() - lamp.z)) <= 1);
            if (least < (m.type() == Marker.Type.POST ? 2.4 : 3.4) || pier) // the lantern of a post hangs one block away from it
                out.say("roads: FAIL marker on a road or pier at %d %d %d, %.1f from the road", lamp.x, lamp.y, lamp.z, least);
        }
    }

    private Stop end(Road.Point p) {
        return road.contains((int) Math.floor(p.x()), (int) Math.floor(p.z()), 16) ? new Stop(p.x(), p.y() + 1.5, p.z(), p.y() + 2.6, false) : null;
    }

    private Stop stop(Lamp lamp) {
        if (lamp == null) return null;
        boolean fire = road.type(lamp.x, lamp.y, lamp.z) == Material.CAMPFIRE, hanging = !fire && road.type(lamp.x, lamp.y + 1, lamp.z).name().endsWith("FENCE");
        // On foot beside the marker, or in a boat beside a raft.
        double eye = lamp.y - (fire ? 5 : hanging ? 3 : 4) + 2.6;
        return new Stop(lamp.x + 0.5, lamp.y + 0.4, lamp.z + 0.5, eye, true);
    }

    /** @param aside how far a player may step sideways or ahead to get a view */
    private boolean sees(Stop from, Stop to, int aside) {
        double dx = to.x - from.x, dz = to.z - from.z, length = Math.sqrt(dx * dx + dz * dz);
        for (int side = -aside; side <= aside; side += 2) for (int ahead = 2; ahead <= 2 + aside; ahead += 2) {
            double x = from.x + dx / length * ahead - dz / length * side, z = from.z + dz / length * ahead + dx / length * side;
            int bx = (int) Math.floor(x), bz = (int) Math.floor(z), ground = Math.max(road.land(bx, bz), (int) Math.floor(from.eye - 2.6));
            double y = road.water(bx, road.land(bx, bz) + 1, bz) ? from.eye : ground + 2.6;
            if (y < from.eye + 3 && clear(x, y, z, to)) return true;
        }
        return false;
    }

    /** Whether the lamp or the upper part of its post can be seen. */
    private boolean clear(double x, double y, double z, Stop to) {
        return clear(x, y, z, to, 0) || clear(x, y, z, to, 1) || clear(x, y, z, to, 2);
    }

    private boolean clear(double x, double y, double z, Stop to, int lower) {
        double dx = to.x - x, dy = to.y - lower - y, dz = to.z - z, length = Math.sqrt(dx * dx + dy * dy + dz * dz);
        for (double t = 0.2; t < length - 1.2; t += 0.2) {
            int bx = (int) Math.floor(x + dx * t / length), by = (int) Math.floor(y + dy * t / length), bz = (int) Math.floor(z + dz * t / length);
            Material m = road.type(bx, by, bz);
            if (m.isOccluding() || Tag.LEAVES.isTagged(m)) return false;
        }
        return true;
    }

    /** Columns in jungle or swamp, not close to a marker, whose surface is not the same as without the plugin. */
    private int untouched(List<Lamp> lamps) {
        int changed = 0;
        for (int x = road.minX + 16; x < road.minX + road.size - 16; x++) for (int z = road.minZ + 16; z < road.minZ + road.size - 16; z++) {
            int bx = x, bz = z, y = plain.land(x, z);
            if (System.getProperty("minebahn.vanilla") != null && (back.land(x, z) != y || back.type(x, back.land(x, z), z) != plain.type(x, y, z))
                && Settings.DEFAULT.excludedBiomes().contains(oracle.biome(x, y, z))) {
                out.say("roads: vanilla differs at %d %d: %s at %d, in reverse order %s at %d", x, z, plain.type(x, y, z), y, back.type(x, back.land(x, z), z), back.land(x, z));
            }
            if (road.land(x, z) == y && road.type(x, y, z) == plain.type(x, y, z)) continue;
            if (road.type(x, y, z) == Material.DIRT || plain.type(x, y, z) == Material.DIRT) continue; // under a tree, in vanilla's own order
            if (!Settings.DEFAULT.excludedBiomes().contains(oracle.biome(x, y, z))) continue;
            if (lamps.stream().anyMatch(l -> Math.abs(l.x - bx) <= 2 && Math.abs(l.z - bz) <= 2)) continue;
            // Different between two orders of generation as well: that is vanilla's own doing, such as dirt under a large tree.
            if (road.land(x, z) != back.land(x, z) || road.type(x, road.land(x, z), z) != back.type(x, back.land(x, z), z)) continue;
            if (back.land(x, z) != y && road.logs(x, z, 3) + plain.logs(x, z, 3) > 0) continue;
            if (changed++ < 3) out.say("roads: excluded land changed at %d %d: %s at %d, was %s at %d", x, z, road.type(x, road.land(x, z), z), road.land(x, z), plain.type(x, y, z), y);
        }
        return changed;
    }
}
