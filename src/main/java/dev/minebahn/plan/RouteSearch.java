package dev.minebahn.plan;

import dev.minebahn.plan.VillageGraph.Node;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.Predicate;

/** Cheapest path over a coarse grid of points. */
final class RouteSearch {

    /** Distance between grid points in blocks. */
    static final int STEP = 16;

    /** Grid of the last search, which finds short detours around small peaks. */
    private static final int FINE = 8;

    /** The last search stays this close to the detailed result. */
    private static final int NARROW = 24;

    /** Grid of the rough search. A multiple of {@link #STEP}, so both searches share their height lookups. */
    private static final int WIDE = 48;

    /** The detailed search stays this close to the rough result. */
    private static final int CORRIDOR = 48;

    /** Extra cost of leaving land, so that one wide crossing beats many small ones. */
    private static final double ENTER_WATER = 40;

    /**
     * Extra cost, in blocks of road, for every block up or down. A steady climb costs the same along every route,
     * so this only makes a difference for needless ups and downs (decision D20).
     */
    private static final double CLIMB = 4;

    /** A height difference that costs nothing extra in one step, because the finished road evens it out. */
    private static final int BUMP = 1;

    record Ground(int height, boolean water, boolean excluded) {}

    interface Terrain {
        Ground at(Node gridPoint);
    }

    interface Area {
        boolean contains(double x, double z);
    }

    /** Extra cost of going from one point to the next, such as for a sharp turn at a village street. */
    interface Bend {
        Bend NONE = (from, to) -> 0;

        double cost(Node from, Node to);
    }

    private record Open(Node node, double score) {}

    private RouteSearch() {}

    static Node snap(double x, double z) {
        return snap(x, z, STEP);
    }

    private static Node snap(double x, double z, int step) {
        return new Node((int) Math.floor(x / step + 0.5) * step, (int) Math.floor(z / step + 0.5) * step);
    }

    /**
     * Same as {@link #search}, but much cheaper over long distances: a rough search on a wide grid comes first,
     * then a detailed one close to its result, then a fine one close to that. Falls back to a full search if that finds nothing.
     *
     * @param goals where the route may end; {@code target} is only used to steer the rough search
     */
    static List<Node> find(Terrain terrain, Collection<Node> sources, Collection<Node> goals, Node target, Area rough, Area area, Bend bend) {
        List<Node> path = detailed(terrain, sources, goals, target, rough, area, bend);
        if (path == null) {
            return null;
        }
        Set<Node> corridor = new HashSet<>();
        for (int i = 0; i < path.size(); i++) {
            Node a = path.get(Math.max(0, i - 1)), b = path.get(i);
            for (int x : new int[]{b.x(), (a.x() + b.x()) / 2}) {
                for (int dx = -NARROW; dx <= NARROW; dx += FINE) {
                    for (int dz = -NARROW; dz <= NARROW; dz += FINE) {
                        corridor.add(new Node(x + dx, (x == b.x() ? b.z() : (a.z() + b.z()) / 2) + dz));
                    }
                }
            }
        }
        List<Node> ends = List.of(path.getLast());
        List<Node> fine = search(terrain, List.of(path.getFirst()), ends::contains, ends,
            (x, z) -> corridor.contains(snap(x, z, FINE)) && area.contains(x, z), FINE, bend);
        return fine == null ? path : fine;
    }

    private static List<Node> detailed(Terrain terrain, Collection<Node> sources, Collection<Node> goals, Node target, Area rough, Area area, Bend bend) {
        Set<Node> wanted = new HashSet<>(goals);
        // With many goals, looking at all of them for every point would take longer than it saves.
        Collection<Node> steer = goals.size() <= 12 ? goals : List.of(target);
        List<Node> roughSources = sources.stream().map(n -> snap(n.x(), n.z(), WIDE)).distinct().toList();
        List<Node> guide = search(terrain, roughSources, n -> VillageGraph.distanceSquared(n, target) <= WIDE * WIDE * 4L, List.of(target),
            (x, z) -> rough.contains(x, z) || near(roughSources, x, z), WIDE, Bend.NONE);
        if (guide != null) {
            Set<Node> corridor = new HashSet<>();
            List<Node> along = new ArrayList<>(guide);
            along.add(snap(target.x(), target.z(), WIDE));
            for (int i = 0; i < along.size(); i++) {
                Node a = along.get(i), b = along.get(Math.min(i + 1, along.size() - 1));
                int steps = Math.max(1, (int) Math.sqrt(VillageGraph.distanceSquared(a, b)) / STEP);
                for (int k = 0; k <= steps; k++) {
                    int x = a.x() + (b.x() - a.x()) * k / steps, z = a.z() + (b.z() - a.z()) * k / steps;
                    // Near the ends there must be room to walk around the village.
                    boolean end = i <= 2 || i >= along.size() - 3;
                    int reach = end ? CORRIDOR * 2 : CORRIDOR;
                    for (int dx = -reach; dx <= reach; dx += STEP) {
                        for (int dz = -reach; dz <= reach; dz += STEP) {
                            corridor.add(snap(x + dx, z + dz));
                        }
                    }
                }
            }
            List<Node> path = search(terrain, sources, wanted::contains, steer,
                (x, z) -> corridor.contains(snap(x, z)) && area.contains(x, z), STEP, bend);
            if (path != null) {
                return path;
            }
        }
        return search(terrain, sources, wanted::contains, steer, area, STEP, bend);
    }

    private static boolean near(List<Node> nodes, double x, double z) {
        for (Node n : nodes) {
            if (Math.abs(n.x() - x) <= WIDE && Math.abs(n.z() - z) <= WIDE) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param sources places to start from, all free of charge
     * @param steer   places that direct the search; empty when only {@code goal} is known
     * @return points from source to goal, or null if there is no way
     */
    static List<Node> search(Terrain terrain, Collection<Node> sources, Predicate<Node> goal, Collection<Node> steer, Area area, int step, Bend bend) {
        Map<Node, Double> cost = new HashMap<>();
        Map<Node, Node> from = new HashMap<>();
        Set<Node> done = new HashSet<>();
        PriorityQueue<Open> open = new PriorityQueue<>((p, q) ->
            p.score != q.score ? Double.compare(p.score, q.score) : p.node.compareTo(q.node));
        for (Node source : sources) {
            cost.put(source, 0.0);
            open.add(new Open(source, estimate(source, steer)));
        }
        while (!open.isEmpty()) {
            Node at = open.poll().node;
            if (!done.add(at)) {
                continue;
            }
            if (goal.test(at)) {
                List<Node> path = new ArrayList<>();
                for (Node n = at; n != null; n = from.get(n)) {
                    path.add(n);
                }
                Collections.reverse(path);
                return path;
            }
            Ground here = terrain.at(at);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    Node next = new Node(at.x() + dx * step, at.z() + dz * step);
                    if (done.contains(next) || !area.contains(next.x(), next.z())
                        || !area.contains((at.x() + next.x()) / 2.0, (at.z() + next.z()) / 2.0)) {
                        continue;
                    }
                    double total = cost.get(at) + stepCost(here, terrain.at(next), dx != 0 && dz != 0 ? step * Math.sqrt(2) : step)
                        + bend.cost(at, next);
                    if (total < cost.getOrDefault(next, Double.MAX_VALUE)) {
                        cost.put(next, total);
                        from.put(next, at);
                        open.add(new Open(next, total + estimate(next, steer)));
                    }
                }
            }
        }
        return null;
    }

    private static double estimate(Node n, Collection<Node> steer) {
        long nearest = Long.MAX_VALUE;
        for (Node target : steer) {
            nearest = Math.min(nearest, VillageGraph.distanceSquared(n, target));
        }
        return steer.isEmpty() ? 0 : Math.sqrt(nearest);
    }

    private static double stepCost(Ground a, Ground b, double length) {
        double slope = Math.abs(a.height - b.height) / length;
        double factor = 1 + 12 * slope * slope + (slope > 0.5 ? 20 * (slope - 0.5) : 0);
        if (b.water) {
            factor += 2;
        }
        if (b.excluded) {
            factor += 2;
        }
        return length * factor + CLIMB * Math.max(0, Math.abs(a.height - b.height) - BUMP) + (b.water && !a.water ? ENTER_WATER : 0);
    }
}
