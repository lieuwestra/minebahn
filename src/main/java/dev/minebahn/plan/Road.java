package dev.minebahn.plan;

import dev.minebahn.plan.VillageGraph.Link;
import dev.minebahn.plan.VillageGraph.Node;

import java.util.ArrayList;
import java.util.List;

/**
 * A finished plan.
 *
 * @param link   the link this road serves, or null for a road to a village's own ocean dock
 * @param points centre line, about {@link Shaper#SPACING} blocks apart
 * @param heights the exact height of the road at every block along the line
 * @param markers show the way where no road is built
 */
public record Road(Link link, Node village, List<Point> points, List<Dock> docks, Heights heights, List<Marker> markers) {

    public enum Kind { ROAD, FORD, FERRY, ICE, GAP }

    /** Whether blocks are placed there; otherwise there are only markers. */
    public static boolean built(Kind kind) {
        return kind == Kind.ROAD || kind == Kind.FORD;
    }

    /** @param ground predicted land height, or water surface; {@code y} is the planned height of the road */
    public record Point(double x, double z, int ground, double y, Kind kind) {}

    /** A landing place on the last piece of land; the direction points over the water. */
    public record Dock(double x, double z, double dirX, double dirZ, Pier pier) {}

    public record Section(Kind kind, int from, int to) {}

    public List<Section> sections() {
        return sections(points);
    }

    static List<Section> sections(List<Point> points) {
        List<Section> out = new ArrayList<>();
        int from = 0;
        for (int i = 1; i <= points.size(); i++) {
            if (i == points.size() || points.get(i).kind() != points.get(from).kind()) {
                out.add(new Section(points.get(from).kind(), from, i - 1));
                from = i;
            }
        }
        return out;
    }

    /** The markers of one section, in the order of the route. */
    public List<Marker> markers(Section section) {
        return markers.stream().filter(m -> {
            boolean water = m.type() == Marker.Type.BEACON;
            Section closest = null;
            double least = Double.MAX_VALUE;
            for (Section s : sections()) {
                for (int i = s.from(); i <= s.to() && !built(s.kind()) && water == (s.kind() != Kind.GAP); i++) {
                    double far = Math.hypot(m.x() + 0.5 - points.get(i).x, m.z() + 0.5 - points.get(i).z);
                    if (far < least) {
                        least = far;
                        closest = s;
                    }
                }
            }
            return section.equals(closest);
        }).toList();
    }

    /** The height in half blocks at the place on this road closest to a point, or null if that is further than {@code reach}. */
    Integer heightNear(double x, double z, double reach) {
        Integer height = null;
        double best = reach * reach;
        for (int i = 1; i < points.size(); i++) {
            Point a = points.get(i - 1), b = points.get(i);
            if (Math.abs(a.x - x) > reach + 8 || Math.abs(a.z - z) > reach + 8 || a.kind != Kind.ROAD || b.kind != Kind.ROAD) {
                continue;
            }
            double dx = b.x - a.x, dz = b.z - a.z, length = dx * dx + dz * dz;
            double t = length == 0 ? 0 : Math.clamp(((x - a.x) * dx + (z - a.z) * dz) / length, 0, 1);
            double ox = x - a.x - t * dx, oz = z - a.z - t * dz, distance = ox * ox + oz * oz;
            if (distance <= best) {
                best = distance;
                height = heights.at(i, t);
            }
        }
        return height;
    }

    public double length(Kind kind) {
        return points.stream().filter(p -> p.kind() == kind).count() * Shaper.SPACING;
    }
}
