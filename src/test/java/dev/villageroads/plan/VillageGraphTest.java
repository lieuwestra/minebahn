package dev.villageroads.plan;

import dev.villageroads.plan.VillageGraph.Link;
import dev.villageroads.plan.VillageGraph.Node;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VillageGraphTest {

    private static List<Node> villages(long seed, int cells, double chance) {
        Random random = new Random(seed);
        List<Node> nodes = new ArrayList<>();
        for (int x = 0; x < cells; x++) {
            for (int z = 0; z < cells; z++) {
                Node node = new Node((x * 34 + random.nextInt(26)) * 16 + 8, (z * 34 + random.nextInt(26)) * 16 + 8);
                if (random.nextDouble() < chance) {
                    nodes.add(node);
                }
            }
        }
        return nodes;
    }

    private static int networks(List<Node> nodes, Set<Link> links) {
        Map<Node, Node> parent = new HashMap<>();
        nodes.forEach(n -> parent.put(n, n));
        for (Link l : links) {
            parent.put(root(parent, l.a()), root(parent, l.b()));
        }
        Set<Node> roots = new HashSet<>();
        nodes.forEach(n -> roots.add(root(parent, n)));
        return roots.size();
    }

    private static Node root(Map<Node, Node> parent, Node n) {
        while (!parent.get(n).equals(n)) {
            n = parent.get(n);
        }
        return n;
    }

    @Test
    void middleVillageReplacesDirectLink() {
        Node a = new Node(0, 0), b = new Node(500, 10), c = new Node(1000, 0);
        assertEquals(Set.of(new Link(a, b), new Link(b, c)), VillageGraph.links(List.of(a, b, c), 4000, 3));
    }

    @Test
    void respectsMaximumLength() {
        assertTrue(VillageGraph.links(List.of(new Node(0, 0), new Node(4001, 0)), 4000, 3).isEmpty());
        assertEquals(1, VillageGraph.links(List.of(new Node(0, 0), new Node(4000, 0)), 4000, 3).size());
    }

    @Test
    void doesNotDependOnInputOrder() {
        List<Node> nodes = villages(1, 14, 0.5);
        Set<Link> expected = VillageGraph.links(nodes, 4000, 3);
        Collections.shuffle(nodes, new Random(7));
        assertEquals(expected, VillageGraph.links(nodes, 4000, 3));
    }

    @Test
    void limitNeverSplitsANetwork() {
        for (long seed = 0; seed < 8; seed++) {
            List<Node> nodes = villages(seed, 14, 0.4);
            Set<Link> all = VillageGraph.neighbourLinks(nodes, 4000);
            Set<Link> limited = VillageGraph.links(nodes, 4000, 3);
            assertTrue(all.containsAll(limited));
            assertEquals(networks(nodes, all), networks(nodes, limited), "seed " + seed);
        }
    }

    @Test
    void straightLinksNeverCross() {
        for (long seed = 0; seed < 8; seed++) {
            List<Link> links = List.copyOf(VillageGraph.links(villages(seed, 14, 0.4), 4000, 3));
            for (Link p : links) {
                for (Link q : links) {
                    assertFalse(crosses(p, q), p + " crosses " + q);
                }
            }
        }
    }

    private static boolean crosses(Link p, Link q) {
        return side(p, q.a()) * side(p, q.b()) < 0 && side(q, p.a()) * side(q, p.b()) < 0;
    }

    private static int side(Link l, Node n) {
        return Long.signum((long) (l.b().x() - l.a().x()) * (n.z() - l.a().z())
            - (long) (l.b().z() - l.a().z()) * (n.x() - l.a().x()));
    }
}
