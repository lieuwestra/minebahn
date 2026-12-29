package dev.villageroads.plan;

import dev.villageroads.plan.VillageGraph.Link;
import dev.villageroads.plan.VillageGraph.Node;

import java.util.ArrayList;
import java.util.List;

/**
 * A finished plan.
 *
 * @param link   the link this road serves, or null for a road to a village's own ocean dock
 * @param points centre line, about {@link Shaper#SPACING} blocks apart
 */
public record Road(Link link, Node village, List<Point> points, List<Dock> docks) {

    public enum Kind { ROAD, FORD, FERRY, ICE, GAP }

    /** @param ground predicted land height, or water surface; {@code y} is the planned height of the road */
    public record Point(double x, double z, int ground, double y, Kind kind) {}

    /** A landing place on the last piece of land; the direction points over the water. */
    public record Dock(double x, double z, double dirX, double dirZ) {}

    public record Section(Kind kind, int from, int to) {}

    public List<Section> sections() {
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

    public double length(Kind kind) {
        return points.stream().filter(p -> p.kind() == kind).count() * Shaper.SPACING;
    }
}
