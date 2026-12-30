package dev.minebahn.plan;

import dev.minebahn.plan.VillageGraph.Link;
import dev.minebahn.plan.VillageGraph.Node;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class RouteStoreTest {

    private static final int SIZE = 1800;

    @TempDir Path folder;

    private RouteStore open(String fingerprint) {
        return RouteStore.open(folder.resolve("cache/routes.bin"), fingerprint, (what, why) -> fail(what, why));
    }

    /** All roads in an area, by link or by village for a dock. */
    private static Map<Object, Optional<Road>> plan(NetworkPlanner planner) {
        Map<Object, Optional<Road>> out = new HashMap<>();
        List<Node> villages = planner.villagesIn(-2 * SIZE, -SIZE, SIZE, SIZE);
        Set<Link> links = new LinkedHashSet<>();
        villages.forEach(v -> links.addAll(planner.links(v)));
        links.forEach(l -> out.put(l, planner.road(l)));
        villages.forEach(v -> out.put(v, planner.dockRoad(v)));
        return out;
    }

    private static NetworkPlanner planner(RouteStore store) {
        return new NetworkPlanner(new FakeLand(5), Settings.DEFAULT, store);
    }

    @Test
    void roadsComeBackTheSameAfterARestart() {
        Map<Object, Optional<Road>> expected = plan(planner(RouteStore.NONE));
        assertTrue(expected.values().stream().flatMap(Optional::stream).anyMatch(r -> !r.markers().isEmpty()));
        assertTrue(expected.values().stream().flatMap(Optional::stream).anyMatch(r -> r.link() == null && !r.docks().isEmpty()));
        try (RouteStore store = open("a")) {
            assertEquals(expected, plan(planner(store)));
        }
        try (RouteStore store = open("a")) {
            NetworkPlanner again = planner(store);
            assertEquals(expected, plan(again));
            assertEquals(0, again.stats().roads(), "planned again");
            assertEquals(expected.size(), store.stats().routes());
            Node village = again.villagesIn(-SIZE, -SIZE, SIZE, SIZE).getFirst();
            assertEquals(planner(RouteStore.NONE).layout(village), again.layout(village));
        }
    }

    @Test
    void routesOfAnotherWorldOrVersionAreNotUsed() {
        try (RouteStore store = open("a")) {
            plan(planner(store));
            assertTrue(store.stats().routes() > 0);
        }
        try (RouteStore store = open("another")) {
            assertEquals(0, store.stats().routes());
        }
        try (RouteStore store = open("a")) {
            assertEquals(0, store.stats().routes(), "the file was replaced");
        }
    }

    @Test
    void damageOnlyCostsTime() throws IOException {
        Map<Object, Optional<Road>> expected;
        try (RouteStore store = open("a")) {
            expected = plan(planner(store));
        }
        Path file = folder.resolve("cache/routes.bin");
        byte[] good = Files.readAllBytes(file);
        for (int k = 1; k <= 12; k++) {
            byte[] bad = good.clone();
            int at = good.length * k / 13;
            if (k % 3 == 0) {
                bad = java.util.Arrays.copyOf(good, at); // the server stopped halfway
            } else if (k % 3 == 1) {
                bad[at] ^= 0x15;
            } else {
                java.util.Arrays.fill(bad, at, Math.min(bad.length, at + 5_000), (byte) 0);
            }
            Files.write(file, bad);
            try (RouteStore store = open("a")) {
                assertEquals(expected, plan(planner(store)), "damaged at " + at);
            }
            try (RouteStore store = open("a")) {
                NetworkPlanner again = planner(store);
                assertEquals(expected, plan(again));
                assertEquals(0, again.stats().roads(), "not repaired at " + at);
            }
        }
    }

    @Test
    void planningGoesOnWithoutAUsableFile() throws IOException {
        Path blocked = folder.resolve("file");
        Files.writeString(blocked, "not a folder");
        int[] reports = {0};
        RouteStore store = RouteStore.open(blocked.resolve("routes.bin"), "a", (what, why) -> reports[0]++);
        NetworkPlanner planner = planner(store);
        assertFalse(plan(planner).isEmpty());
        assertEquals(1, reports[0]);
        try (RouteStore closed = open("a")) {
            closed.close();
            assertFalse(plan(planner(closed)).isEmpty());
        }
    }
}
