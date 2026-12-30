package dev.minebahn.map;

import dev.minebahn.plan.Marker;
import dev.minebahn.plan.NetworkPlanner;
import dev.minebahn.plan.Road;
import dev.minebahn.plan.Road.Kind;
import dev.minebahn.plan.Road.Point;
import dev.minebahn.plan.VillageGraph.Node;
import dev.minebahn.terrain.TerrainOracle;
import dev.minebahn.terrain.TerrainOracle.StreetEnd;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Measures what players see: how roads leave a village, needless ups and downs, and the slope of plank decks (decision D20). */
public final class RoadQuality {

    /** A hump is looked for within this many points (32 blocks) on both sides of its top. */
    private static final int HUMP = 8;
    private static final int[] ANGLES = {10, 20, 45, 90, 180};
    private static final int[] HUMPS = {3, 5, 8};

    private record Worst(double value, String text) {}

    private RoadQuality() {}

    public static List<String> report(TerrainOracle oracle, NetworkPlanner planner, List<Road> roads) {
        int[] angles = new int[ANGLES.length], humps = new int[HUMPS.length], decks = new int[3];
        double blocks = 0, climbed = 0, steepest = 0;
        String steepAt = "";
        List<Worst> bends = new ArrayList<>(), tops = new ArrayList<>(), climbs = new ArrayList<>();
        for (Road road : roads) {
            List<Point> p = road.points();
            if (road.link() != null) {
                bend(oracle, planner, road.link().a(), p, angles, bends);
                bend(oracle, planner, road.link().b(), p.reversed(), angles, bends);
            }
            for (Road.Section s : road.sections()) {
                if (s.kind() != Kind.ROAD) continue;
                int last = -HUMP;
                double most = 0;
                int where = s.from();
                for (int i = s.from(); i <= s.to(); i++) {
                    Point q = p.get(i);
                    if (i > s.from()) {
                        blocks += 4;
                        climbed += Math.abs(q.y() - p.get(i - 1).y());
                    }
                    if (i >= s.from() + 16 && Math.abs(q.y() - p.get(i - 16).y()) > most) {
                        most = Math.abs(q.y() - p.get(i - 16).y());
                        where = i - 8;
                    }
                    double left = q.y(), right = q.y();
                    boolean top = true;
                    for (int k = 1; k <= HUMP; k++) {
                        if (i - k >= s.from()) {
                            left = Math.min(left, p.get(i - k).y());
                            top &= p.get(i - k).y() <= q.y();
                        }
                        if (i + k <= s.to()) {
                            right = Math.min(right, p.get(i + k).y());
                            top &= p.get(i + k).y() <= q.y();
                        }
                    }
                    double hump = q.y() - Math.max(left, right);
                    if (top && hump >= HUMPS[0] && i - last >= HUMP) {
                        last = i;
                        for (int k = 0; k < HUMPS.length; k++) if (hump >= HUMPS[k]) humps[k]++;
                        tops.add(new Worst(hump, "%.0f at %.0f %.0f".formatted(hump, q.x(), q.z())));
                    }
                    if (i >= s.from() + 2 && i <= s.to() - 2 && q.y() - q.ground() > 6) {
                        double slope = Math.abs(p.get(i + 2).y() - p.get(i - 2).y()) / 16;
                        decks[slope <= 0.2 ? 0 : slope <= 0.5 ? 1 : 2]++;
                        if (slope > steepest) {
                            steepest = slope;
                            steepAt = " at %.0f %.0f".formatted(q.x(), q.z());
                        }
                    }
                }
                climbs.add(new Worst(most, "%.0f at %.0f %.0f".formatted(most, p.get(where).x(), p.get(where).z())));
            }
        }
        int fordPoints = 0, high = 0, sides = 0, piers = 0;
        List<Worst> missing = new ArrayList<>(), atStreet = new ArrayList<>();
        for (Road road : roads) {
            List<Point> p = road.points();
            piers += road.docks().size();
            for (Road.Dock d : road.docks()) {
                for (Node v : road.link() == null ? List.of(road.village()) : List.of(road.link().a(), road.link().b())) {
                    for (StreetEnd end : planner.layout(v).streetEnds()) {
                        if (Math.abs(end.pos().x() + 0.5 - d.x()) + Math.abs(end.pos().z() + 0.5 - d.z()) > 0.1) continue;
                        double step = end.pos().y() - d.pier().water() - 0.5;
                        atStreet.add(new Worst(Math.abs(step), "%.1f at %.0f %.0f".formatted(step, d.x(), d.z())));
                    }
                }
            }
            for (int i = 0; i < p.size(); i++) {
                Point at = p.get(i);
                if (at.kind() == Kind.FORD) {
                    fordPoints++;
                    if (at.y() != at.ground() - 1) high++;
                }
                for (int next = i - 1; next <= i + 1; next += 2) {
                    if (next < 0 || next >= p.size() || at.kind() == Kind.FERRY || p.get(next).kind() != Kind.FERRY) continue;
                    sides++;
                    if (road.docks().stream().noneMatch(d -> d.x() == at.x() && d.z() == at.z())) {
                        missing.add(new Worst(sides, "%.0f %.0f (%s, road %.1f above the water)".formatted(at.x(), at.z(), at.kind(), at.y() - p.get(next).ground())));
                    }
                }
            }
        }
        return List.of(
            markers(roads),
            "docks directly at a street end: %d; street above the deck: %s".formatted(atStreet.size(), worst(atStreet)),
            "ford points %d, of which higher than planned %d; docks %d; ferry landings %d, of which %d without a dock: %s".formatted(fordPoints, high, piers, sides, missing.size(), worst(missing)),
            "angle between street and road up to %s degrees: %s; most: %s".formatted(Arrays.toString(ANGLES), Arrays.toString(angles), worst(bends)),
            "humps of at least %s blocks: %s in %.1f km, up and down %.0f blocks per km; highest: %s".formatted(
                Arrays.toString(HUMPS), Arrays.toString(humps), blocks / 1000, climbed / blocks * 1000, worst(tops)),
            "points high above the land, slope up to 0.2 | 0.5 | more: %s, steepest %.2f%s".formatted(Arrays.toString(decks), steepest, steepAt),
            "longest climbs in 64 blocks of road: " + worst(climbs));
    }

    /** The parts without a road: how many there are, how long, and how far apart their markers stand. */
    private static String markers(List<Road> roads) {
        Map<String, List<Integer>> lengths = new TreeMap<>(), counts = new TreeMap<>();
        Map<String, Double> widest = new TreeMap<>();
        Map<String, Integer> biomes = new TreeMap<>();
        List<Double> ends = new ArrayList<>();
        for (Road road : roads) {
            road.markers().forEach(m -> biomes.merge(m.type() + " " + m.biome().substring(m.biome().indexOf(':') + 1), 1, Integer::sum));
            List<Point> p = road.points();
            for (Road.Section s : road.sections()) {
                if (Road.built(s.kind())) continue;
                String kind = s.kind().name();
                lengths.computeIfAbsent(kind, k -> new ArrayList<>()).add((s.to() - s.from() + 1) * 4);
                List<double[]> stops = new ArrayList<>();
                if (s.from() > 0) stops.add(new double[]{p.get(s.from() - 1).x(), p.get(s.from() - 1).z()});
                List<Marker> own = road.markers(s);
                own.forEach(m -> stops.add(new double[]{m.x() + 0.5, m.z() + 0.5}));
                if (!own.isEmpty()) {
                    if (s.from() > 0 && Road.built(p.get(s.from() - 1).kind())) ends.add(away(p.get(s.from() - 1), own.getFirst()));
                    if (s.to() < p.size() - 1 && Road.built(p.get(s.to() + 1).kind())) ends.add(away(p.get(s.to() + 1), own.getLast()));
                }
                if (s.to() < p.size() - 1) stops.add(new double[]{p.get(s.to() + 1).x(), p.get(s.to() + 1).z()});
                counts.computeIfAbsent(kind, k -> new ArrayList<>()).add(stops.size());
                for (int i = 1; i < stops.size(); i++) {
                    widest.merge(kind, Math.hypot(stops.get(i)[0] - stops.get(i - 1)[0], stops.get(i)[1] - stops.get(i - 1)[1]), Math::max);
                }
            }
        }
        StringBuilder out = new StringBuilder("markers " + biomes + ";");
        lengths.forEach((kind, l) -> out.append(" %s: %d parts, length median %d, most %d, furthest between stops %.0f;".formatted(kind, l.size(),
            l.stream().sorted().toList().get(l.size() / 2), l.stream().max(Integer::compare).orElse(0), widest.getOrDefault(kind, 0.0))));
        ends.sort(null);
        if (!ends.isEmpty()) {
            out.append(" from the end of a road to its marker: %d, median %.1f, 95%% within %.1f, most %.1f;".formatted(ends.size(), ends.get(ends.size() / 2), ends.get(ends.size() * 95 / 100), ends.getLast()));
        }
        out.append(" beacons:");
        roads.stream().map(r -> r.markers().stream().filter(m -> m.type() == Marker.Type.BEACON).toList()).filter(l -> !l.isEmpty())
            .forEach(l -> out.append(" [").append(l.getFirst().biome().substring(l.getFirst().biome().indexOf(':') + 1))
                .append(l.stream().map(m -> " " + m.x() + "/" + m.z()).collect(java.util.stream.Collectors.joining())).append("]"));
        out.append(" lanterns:");
        roads.forEach(r -> r.sections().stream().filter(s -> s.kind() == Kind.GAP).map(r::markers).filter(l -> !l.isEmpty())
            .forEach(l -> out.append(" [").append(l.getFirst().biome().substring(l.getFirst().biome().indexOf(':') + 1)).append(" ")
                .append(l.getFirst().x()).append("/").append(l.getFirst().z()).append(" to ").append(l.getLast().x()).append("/").append(l.getLast().z()).append("]")));
        return out.toString();
    }

    private static double away(Point end, Marker marker) {
        return Math.hypot(marker.x() + 0.5 - end.x(), marker.z() + 0.5 - end.z());
    }

    /** The angle between a street and the first 20 blocks of the road that continues it. */
    private static void bend(TerrainOracle oracle, NetworkPlanner planner, Node village, List<Point> p, int[] angles, List<Worst> all) {
        for (StreetEnd end : planner.layout(village).streetEnds()) {
            double x = end.pos().x() + 0.5, z = end.pos().z() + 0.5;
            if (Math.abs(p.getFirst().x() - x) + Math.abs(p.getFirst().z() - z) > 0.1 || p.size() < 6) continue;
            double dx = p.get(5).x() - x, dz = p.get(5).z() - z;
            double angle = Math.toDegrees(Math.acos(Math.clamp((dx * end.dirX() + dz * end.dirZ()) / Math.sqrt(dx * dx + dz * dz), -1, 1)));
            int k = 0;
            while (angle > ANGLES[k]) k++;
            angles[k]++;
            int[] ahead = new int[4];
            for (int i = 0; i < 4; i++) {
                ahead[i] = oracle.column((int) Math.floor(x + end.dirX() * 8 * (i + 1)), (int) Math.floor(z + end.dirZ() * 8 * (i + 1)), planner.layout(village)).surfaceY() - end.pos().y();
            }
            all.add(new Worst(angle, "%.0f at %.0f %.0f (land straight ahead %s)".formatted(angle, x, z, Arrays.toString(ahead))));
            return;
        }
    }

    private static String worst(List<Worst> all) {
        return String.join(", ", all.stream().sorted(Comparator.comparingDouble(w -> -w.value)).limit(9).map(Worst::text).toList());
    }
}
