package dev.minebahn.map;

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
        return List.of(
            "angle between street and road up to %s degrees: %s; most: %s".formatted(Arrays.toString(ANGLES), Arrays.toString(angles), worst(bends)),
            "humps of at least %s blocks: %s in %.1f km, up and down %.0f blocks per km; highest: %s".formatted(
                Arrays.toString(HUMPS), Arrays.toString(humps), blocks / 1000, climbed / blocks * 1000, worst(tops)),
            "points high above the land, slope up to 0.2 | 0.5 | more: %s, steepest %.2f%s".formatted(Arrays.toString(decks), steepest, steepAt),
            "longest climbs in 64 blocks of road: " + worst(climbs));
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
