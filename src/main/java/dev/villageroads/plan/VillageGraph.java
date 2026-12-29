package dev.villageroads.plan;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Chooses which villages are linked (decisions D4, D14 and D17). */
public final class VillageGraph {

    /** Longest detour, in links, that may replace a village's fourth link. */
    public static final int MAX_DETOUR_LINKS = 10;

    public record Node(int x, int z) implements Comparable<Node> {
        @Override public int compareTo(Node o) {
            return x != o.x ? Integer.compare(x, o.x) : Integer.compare(z, o.z);
        }
    }

    /** A link between two villages; {@code a} always sorts before {@code b}. */
    public record Link(Node a, Node b) {
        public Link {
            if (a.compareTo(b) > 0) {
                Node swap = a;
                a = b;
                b = swap;
            }
        }
        public long lengthSquared() { return distanceSquared(a, b); }
        public double length() { return Math.sqrt(lengthSquared()); }
        public boolean touches(Node n) { return n.equals(a) || n.equals(b); }
        public Node other(Node n) { return n.equals(a) ? b : a; }
    }

    /** Shortest first; ties are broken by position so the order never depends on input order. */
    static final Comparator<Link> BY_LENGTH =
        Comparator.comparingLong(Link::lengthSquared).thenComparing(Link::a).thenComparing(Link::b);

    private VillageGraph() {}

    static long distanceSquared(Node a, Node b) {
        long dx = (long) a.x - b.x;
        long dz = (long) a.z - b.z;
        return dx * dx + dz * dz;
    }

    public static Set<Link> links(List<Node> nodes, int maxLength, int maxLinks) {
        Set<Link> candidates = neighbourLinks(nodes, maxLength);
        Map<Node, List<Link>> byNode = new HashMap<>();
        for (Link link : candidates) {
            byNode.computeIfAbsent(link.a, k -> new ArrayList<>()).add(link);
            byNode.computeIfAbsent(link.b, k -> new ArrayList<>()).add(link);
        }
        byNode.values().forEach(list -> list.sort(BY_LENGTH));

        Set<Link> kept = new HashSet<>();
        for (Link link : candidates) {
            boolean surplus = byNode.get(link.a).indexOf(link) >= maxLinks || byNode.get(link.b).indexOf(link) >= maxLinks;
            if (!surplus || !hasShorterDetour(link, byNode::get)) {
                kept.add(link);
            }
        }
        return kept;
    }

    /** Relative neighbourhood graph: linked unless a third node is closer to both ends. */
    static Set<Link> neighbourLinks(List<Node> nodes, int maxLength) {
        long max = (long) maxLength * maxLength;
        Set<Link> links = new HashSet<>();
        for (int i = 0; i < nodes.size(); i++) {
            for (int j = i + 1; j < nodes.size(); j++) {
                Link link = new Link(nodes.get(i), nodes.get(j));
                if (link.lengthSquared() <= max && nodes.stream().noneMatch(c -> blocks(c, link))) {
                    links.add(link);
                }
            }
        }
        return links;
    }

    private static boolean blocks(Node c, Link link) {
        if (c.equals(link.a) || c.equals(link.b)) {
            return false;
        }
        return BY_LENGTH.compare(new Link(link.a, c), link) < 0 && BY_LENGTH.compare(new Link(c, link.b), link) < 0;
    }

    /** Whether a chain of shorter links, at most {@link #MAX_DETOUR_LINKS} long, joins the ends of a link. */
    static boolean hasShorterDetour(Link link, Function<Node, List<Link>> linksOf) {
        Set<Node> seen = new HashSet<>(Set.of(link.a));
        Deque<Node> frontier = new ArrayDeque<>(seen);
        for (int step = 0; step < MAX_DETOUR_LINKS; step++) {
            Deque<Node> next = new ArrayDeque<>();
            for (Node node : frontier) {
                for (Link via : linksOf.apply(node)) {
                    if (BY_LENGTH.compare(via, link) < 0 && seen.add(via.other(node))) {
                        next.add(via.other(node));
                    }
                }
            }
            if (seen.contains(link.b)) {
                return true;
            }
            frontier = next;
        }
        return false;
    }

    /** Squared distance from a point to the straight line of a link. */
    public static double distanceSquared(Link l, double x, double z) {
        double dx = l.b.x - l.a.x;
        double dz = l.b.z - l.a.z;
        double t = Math.clamp(((x - l.a.x) * dx + (z - l.a.z) * dz) / Math.max(1, dx * dx + dz * dz), 0, 1);
        double ox = l.a.x + t * dx - x;
        double oz = l.a.z + t * dz - z;
        return ox * ox + oz * oz;
    }
}
