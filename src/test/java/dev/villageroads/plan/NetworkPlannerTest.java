package dev.villageroads.plan;

import dev.villageroads.plan.Road.Kind;
import dev.villageroads.plan.Road.Point;
import dev.villageroads.plan.VillageGraph.Link;
import dev.villageroads.plan.VillageGraph.Node;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NetworkPlannerTest {

    private static final int SIZE = 2600;

    private static List<Link> links(NetworkPlanner planner) {
        Set<Link> links = new LinkedHashSet<>();
        planner.villagesIn(-SIZE, -SIZE, SIZE, SIZE).forEach(v -> links.addAll(planner.links(v)));
        return new ArrayList<>(links);
    }

    @Test
    void networkMatchesTheWholeWorldCalculation() {
        FakeLand land = new FakeLand(5);
        NetworkPlanner planner = new NetworkPlanner(land, Settings.DEFAULT);
        int far = 9000;
        List<Node> all = planner.villagesIn(-far, -far, far, far);
        Set<Link> expected = VillageGraph.links(all, 4000, 3);
        for (Node v : planner.villagesIn(-1500, -1500, 1500, 1500)) {
            assertEquals(Set.copyOf(expected.stream().filter(l -> l.touches(v)).toList()), Set.copyOf(planner.links(v)));
        }
    }

    @Test
    void roadsDoNotDependOnTheOrderOfQuestions() {
        FakeLand land = new FakeLand(5);
        NetworkPlanner first = new NetworkPlanner(land, Settings.DEFAULT), second = new NetworkPlanner(land, Settings.DEFAULT);
        List<Link> links = links(first);
        Map<Link, Optional<Road>> expected = new HashMap<>();
        links.forEach(l -> expected.put(l, first.road(l)));
        List<Link> shuffled = new ArrayList<>(links);
        Collections.shuffle(shuffled, new Random(3));
        shuffled.parallelStream().forEach(l -> assertEquals(expected.get(l), second.road(l)));
        assertTrue(expected.values().stream().filter(Optional::isPresent).count() > 20);
    }

    @Test
    void roadsNeverCross() {
        for (long seed = 1; seed <= 4; seed++) {
            NetworkPlanner planner = new NetworkPlanner(new FakeLand(seed), Settings.DEFAULT);
            List<Road> roads = links(planner).parallelStream().map(planner::road).flatMap(Optional::stream).toList();
            for (int i = 0; i < roads.size(); i++) {
                for (int j = i + 1; j < roads.size(); j++) {
                    List<Point> p = roads.get(i).points(), q = roads.get(j).points();
                    for (int a = 1; a < p.size(); a++) {
                        for (int b = 1; b < q.size(); b++) {
                            if (Math.abs(p.get(a).x() - q.get(b).x()) > 10 || Math.abs(p.get(a).z() - q.get(b).z()) > 10) continue;
                            assertNull(NetworkPlanner.meeting(xz(p.get(a - 1)), xz(p.get(a)), xz(q.get(b - 1)), xz(q.get(b))),
                                roads.get(i).link() + " meets " + roads.get(j).link());
                        }
                    }
                }
            }
        }
    }

    private static double[] xz(Point p) {
        return new double[]{p.x(), p.z()};
    }

    @Test
    void waterAndJungleAreHandled() {
        NetworkPlanner planner = new NetworkPlanner(new FakeLand(5), Settings.DEFAULT);
        Set<Kind> seen = new LinkedHashSet<>();
        for (Link link : links(planner)) {
            planner.road(link).ifPresent(road -> road.points().forEach(p -> {
                seen.add(p.kind());
                if (p.x() > 904 && p.x() < 1096) assertEquals(Kind.GAP, p.kind());
                if (p.kind() == Kind.ROAD) assertTrue(p.x() >= -1500 && !(p.x() > 900.5 && p.x() < 1099));
            }));
        }
        assertTrue(seen.containsAll(List.of(Kind.ROAD, Kind.FORD, Kind.GAP)), seen.toString());
    }

    @Test
    void villagesNearTheOceanGetADock() {
        int docks = 0;
        for (long seed = 1; seed <= 6; seed++) {
            NetworkPlanner planner = new NetworkPlanner(new FakeLand(seed), Settings.DEFAULT);
            for (Node v : planner.villagesIn(-1500, -SIZE, 1500, SIZE)) {
                Optional<Road> dock = planner.dockRoad(v);
                if (v.x() - 40 > -1500 + 128 + 16) assertTrue(dock.isEmpty(), "too far from the ocean: " + v);
                if (dock.isPresent()) {
                    docks++;
                    assertTrue(dock.get().docks().getFirst().x() < -1490);
                    assertTrue(dock.get().docks().getFirst().dirX() < 0);
                }
            }
        }
        assertTrue(docks > 3, "docks: " + docks);
    }

    @Test
    void crossingWidthDecidesBetweenFordAndFerry() {
        boolean[] water = new boolean[30], excluded = new boolean[30];
        for (int i = 2; i < 14; i++) water[i] = true;     // 48 blocks
        for (int i = 14 + 2; i < 29; i++) water[i] = true;   // 52 blocks
        Kind[] kinds = Shaper.kinds(water, new boolean[30], excluded, Settings.DEFAULT);
        assertEquals(Kind.FORD, kinds[5]);
        assertEquals(Kind.FERRY, kinds[17]);
        assertEquals(Kind.ROAD, kinds[15]);
        assertNull(Shaper.kinds(allTrue(501), new boolean[501], new boolean[501], Settings.DEFAULT));
    }

    private static boolean[] allTrue(int n) {
        boolean[] out = new boolean[n];
        java.util.Arrays.fill(out, true);
        return out;
    }

    @Test
    void scrapsBetweenGapsAreDropped() {
        boolean[] excluded = new boolean[40];
        for (int i = 5; i < 10; i++) excluded[i] = true;
        for (int i = 14; i < 20; i++) excluded[i] = true;  // 16 blocks of road in between
        for (int i = 30; i < 33; i++) excluded[i] = true;  // 40 blocks of road in between
        Kind[] kinds = Shaper.kinds(new boolean[40], new boolean[40], excluded, Settings.DEFAULT);
        assertEquals(Kind.GAP, kinds[12]);
        assertEquals(Kind.ROAD, kinds[25]);
        assertEquals(Kind.ROAD, kinds[2]);
    }

    @Test
    void tinyIslandsDoNotSplitAFerry() {
        boolean[] water = new boolean[40];
        for (int i = 3; i < 17; i++) water[i] = true;
        for (int i = 20; i < 35; i++) water[i] = true;   // 12 blocks of land in between
        Kind[] kinds = Shaper.kinds(water, new boolean[40], new boolean[40], Settings.DEFAULT);
        assertEquals(Kind.FERRY, kinds[18]);
        assertEquals(Kind.ROAD, kinds[2]);
        assertEquals(Kind.ROAD, kinds[35]);
    }

    @Test
    void roadsStopAtTheIce() {
        boolean[] water = new boolean[60], ice = new boolean[60];
        for (int i = 5; i < 25; i++) water[i] = ice[i] = true;
        for (int i = 35; i < 55; i++) water[i] = true;
        for (int i = 35; i < 45; i++) ice[i] = true;     // only half frozen
        Kind[] kinds = Shaper.kinds(water, ice, new boolean[60], Settings.DEFAULT);
        assertEquals(Kind.ICE, kinds[10]);
        assertEquals(Kind.FERRY, kinds[40]);
    }

    @Test
    void lookupByPlaceNeverMissesARoad() {
        NetworkPlanner planner = new NetworkPlanner(new FakeLand(5), Settings.DEFAULT);
        List<Road> all = new ArrayList<>(links(planner).stream().map(planner::road).flatMap(Optional::stream).toList());
        planner.villagesIn(-SIZE, -SIZE, SIZE, SIZE).forEach(v -> planner.dockRoad(v).ifPresent(all::add));
        int size = 256, margin = 16;
        for (int x = -1536; x < 1536; x += size) {
            for (int z = -1536; z < 1536; z += size) {
                Set<Road> found = Set.copyOf(planner.roadsNear(x, z, size, margin));
                for (Road road : all) {
                    int x0 = x - margin, z0 = z - margin, side = size + 2 * margin;
                    if (road.points().stream().anyMatch(p -> p.x() >= x0 && p.x() < x0 + side && p.z() >= z0 && p.z() < z0 + side)) {
                        assertTrue(found.contains(road), "square " + x + " " + z + " misses " + road.link());
                    }
                }
            }
        }
    }

    @Test
    void roadsPassOverNarrowPits() {
        int[] ground = new int[40];
        java.util.Arrays.fill(ground, 80);
        ground[20] = ground[21] = 28;
        double[] y = Shaper.heights(Shaper.bridgePits(ground), new boolean[40]);
        for (double height : y) assertEquals(80, height, 1e-9);
    }

    @Test
    void cliffsGetSteeperRoads() {
        int[] ground = new int[60];
        for (int i = 0; i < 60; i++) ground[i] = i < 30 ? 70 : 100;
        double[] y = Shaper.heights(ground, new boolean[60]);
        double worst = 0;
        for (int i = 1; i < 60; i++) {
            assertTrue(Math.abs(y[i] - y[i - 1]) <= 4.0001);
            worst = Math.max(worst, Math.abs(y[i] - ground[i]));
        }
        assertEquals(70, y[0], 0.01);
        assertTrue(worst <= 15.01);
    }

    @Test
    void heightsRespectSlopeAndWater() {
        int[] ground = {70, 70, 80, 70, 70, 66, 62, 62, 62, 75, 75};
        boolean[] water = {false, false, false, false, false, false, true, true, true, false, false};
        double[] y = Shaper.heights(ground, water);
        for (int i = 1; i < y.length; i++) assertTrue(Math.abs(y[i] - y[i - 1]) <= 4.0001);
        assertArrayEquals(new double[]{62, 62, 62}, new double[]{y[6], y[7], y[8]}, 1e-9);
    }
}
