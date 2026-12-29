package dev.minebahn.plan;

import dev.minebahn.plan.Road.Kind;
import dev.minebahn.plan.Road.Point;
import dev.minebahn.plan.VillageGraph.Link;
import dev.minebahn.plan.VillageGraph.Node;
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
                // The jungle is every whole block from 901 to 1099.
                if (p.kind() == Kind.ROAD) assertTrue(p.x() >= -1500 && !(p.x() >= 901 && p.x() < 1100), "road at " + p);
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
        double[] y = heights(Shaper.bridgePits(ground), new boolean[40]);
        for (double height : y) assertEquals(80, height, 1e-9);
    }

    @Test
    void cliffsGetSteeperRoads() {
        int[] ground = new int[60];
        for (int i = 0; i < 60; i++) ground[i] = i < 30 ? 70 : 100;
        double[] y = heights(ground, new boolean[60]);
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
        double[] y = heights(ground, water);
        for (int i = 1; i < y.length; i++) assertTrue(Math.abs(y[i] - y[i - 1]) <= 4.0001);
        assertArrayEquals(new double[]{62, 62, 62}, new double[]{y[6], y[7], y[8]}, 1e-9);
    }

    private static double[] heights(int[] ground, boolean[] fixed) {
        return Shaper.heights(java.util.Arrays.stream(ground).asDoubleStream().toArray(), fixed, new boolean[ground.length], lengths(ground.length));
    }

    private static double[] lengths(int n) {
        double[] out = new double[n];
        java.util.Arrays.fill(out, Shaper.SPACING);
        return out;
    }

    /** Neighbouring heights may differ by a slab, or by stairs between two whole blocks. */
    private static void assertWalkable(List<Integer> heights) {
        for (int i = 1; i < heights.size(); i++) {
            int a = heights.get(i - 1), b = heights.get(i), step = Math.abs(a - b);
            assertTrue(step <= 1 || step == 2 && a % 2 == 0, "from " + a + " to " + b);
        }
    }

    @Test
    void everyRoadIsWalkable() {
        for (long seed = 1; seed <= 4; seed++) {
            NetworkPlanner planner = new NetworkPlanner(new FakeLand(seed), Settings.DEFAULT);
            links(planner).parallelStream().map(planner::road).flatMap(Optional::stream).forEach(r -> assertWalkable(r.heights().all()));
            planner.villagesIn(-SIZE, -SIZE, SIZE, SIZE).forEach(v -> planner.dockRoad(v).ifPresent(r -> assertWalkable(r.heights().all())));
        }
    }

    @Test
    void smallBumpsAreIgnoredAndHillsAreFollowed() {
        double[] y = new double[40];
        java.util.Arrays.fill(y, 70);
        y[10] = 71;
        for (int i = 20; i < 40; i++) y[i] = Math.min(80, 70 + (i - 19));
        Heights heights = Heights.fit(y, new boolean[40], lengths(40));
        assertWalkable(heights.all());
        assertEquals(140, heights.at(10, 1));
        assertEquals(160, heights.at(35, 0.5));
    }

    @Test
    void steepLandGetsStairsThatStartAndEndOnWholeBlocks() {
        double[] y = new double[30];
        for (int i = 0; i < 30; i++) y[i] = 70 + 4 * Math.clamp(i - 10, 0, 8);
        Heights heights = Heights.fit(y, new boolean[30], lengths(30));
        assertWalkable(heights.all());
        assertEquals(140, heights.at(1, 0));
        assertEquals(204, heights.at(29, 1));
    }

    @Test
    void sideRoadsStartAtTheHeightOfTheRoadTheyLeave() {
        int joined = 0;
        for (long seed = 1; seed <= 6; seed++) {
            NetworkPlanner planner = new NetworkPlanner(new FakeLand(seed), Settings.DEFAULT);
            for (Node v : planner.villagesIn(-1500, -SIZE, 1500, SIZE)) {
                Optional<Road> dock = planner.dockRoad(v);
                if (dock.isEmpty()) continue;
                Point start = dock.get().points().getFirst();
                for (Link link : planner.links(v)) {
                    Integer other = planner.road(link).map(r -> r.heightNear(start.x(), start.z(), 0.01)).orElse(null);
                    if (other != null) {
                        joined++;
                        assertEquals(other / 2.0, start.y(), 0.51);
                    }
                }
            }
        }
        assertTrue(joined > 0);
    }

    // ---- decision D20 -----------------------------------------------------------------------------------

    private static List<Node> route(RouteSearch.Terrain land) {
        Node from = new Node(0, 0), to = new Node(480, 0);
        return RouteSearch.find(land, List.of(from), List.of(to), to, (x, z) -> true, (x, z) -> true, RouteSearch.Bend.NONE);
    }

    private static int climbed(RouteSearch.Terrain land, List<Node> path) {
        int sum = 0;
        for (int i = 1; i < path.size(); i++) sum += Math.abs(land.at(path.get(i)).height() - land.at(path.get(i - 1)).height());
        return sum;
    }

    @Test
    void smallPeaksAreWalkedAround() {
        RouteSearch.Terrain peak = n -> new RouteSearch.Ground(
            70 + (int) Math.max(0, 12 - Math.sqrt((n.x() - 240.0) * (n.x() - 240.0) + n.z() * (double) n.z()) / 2), false, false);
        List<Node> path = route(peak);
        assertTrue(climbed(peak, path) <= 4, "up and down " + climbed(peak, path));
        assertTrue(path.stream().allMatch(n -> Math.abs(n.z()) <= 48), "a short detour is enough: " + path);
    }

    @Test
    void longClimbsAreKept() {
        RouteSearch.Terrain slope = n -> new RouteSearch.Ground(70 + Math.clamp((n.x() - 200) / 2, 0, 40), false, false);
        List<Node> path = route(slope);
        double length = 0;
        for (int i = 1; i < path.size(); i++) length += Math.sqrt(VillageGraph.distanceSquared(path.get(i - 1), path.get(i)));
        assertTrue(length < 480 * 1.1, "no detour: " + length);
        assertEquals(40, climbed(slope, path));
        int[] ground = new int[60];
        for (int i = 0; i < 60; i++) ground[i] = 70 + 3 * Math.clamp(i - 20, 0, 15);
        assertArrayEquals(ground, Shaper.cutPeaks(ground));
    }

    @Test
    void narrowPeaksAreCutAndLowBumpsAreNot() {
        int[] ground = new int[40];
        java.util.Arrays.fill(ground, 70);
        ground[9] = ground[10] = 72;
        ground[24] = ground[26] = 73;
        ground[25] = 79;
        int[] cut = Shaper.cutPeaks(ground);
        assertEquals(72, cut[10]);
        assertEquals(70, cut[24]);
        assertEquals(75, cut[25]); // never deeper than 4 blocks
        // A street that ends higher than the land around it is not a peak, and neither is a climb up to it.
        int[] street = new int[30];
        for (int i = 0; i < 30; i++) street[i] = i < 2 ? 75 : i < 20 ? 70 : 50 + i;
        assertArrayEquals(street, Shaper.cutPeaks(street));
    }

    @Test
    void decksAreAlmostLevel() {
        int n = 40;
        double[] y = new double[n];
        boolean[] pit = new boolean[n];
        for (int i = 0; i < n; i++) y[i] = 70 + Math.clamp(i - 15, 0, 10);
        for (int i = 18; i < 23; i++) pit[i] = true;
        double[] wish = Shaper.heights(y, new boolean[n], pit, lengths(n));
        for (int i = 18; i < 23; i++) assertTrue(Math.abs(wish[i + 1] - wish[i]) <= 0.2 * Shaper.SPACING + 1e-9, "slope at " + i);
        Heights heights = Heights.fit(wish, new boolean[n], lengths(n));
        assertTrue(heights.gentle(20, 0.5));
        assertTrue(!Heights.fit(new double[]{70, 74, 78, 82, 86}, new boolean[5], lengths(5)).gentle(2, 0.5));
    }

    /** The share of roads that leave their village in the direction of the street. */
    private static double straightExits(FakeLand land) {
        NetworkPlanner planner = new NetworkPlanner(land, Settings.DEFAULT);
        int straight = 0, all = 0;
        for (Link link : links(planner)) {
            Optional<Road> road = planner.road(link);
            if (road.isEmpty()) continue;
            Point a = road.get().points().getFirst(), b = road.get().points().get(5);
            for (var end : planner.layout(link.a()).streetEnds()) {
                if (Math.abs(end.pos().x() + 0.5 - a.x()) > 0.1 || Math.abs(end.pos().z() + 0.5 - a.z()) > 0.1) continue;
                all++;
                double along = (b.x() - a.x()) * end.dirX() + (b.z() - a.z()) * end.dirZ();
                double aside = Math.abs((b.x() - a.x()) * end.dirZ() - (b.z() - a.z()) * end.dirX());
                if (along > 0 && aside <= along / 5) straight++;
            }
        }
        assertTrue(all > 10, "exits: " + all);
        return (double) straight / all;
    }

    @Test
    void roadsContinueStreetsInAStraightLineUnlessThereIsAHill() {
        double flat = straightExits(new FakeLand(3) {
            @Override public Column column(int x, int z) { return new Column(70, 70); }
        });
        assertTrue(flat > 0.9, "straight on flat land: " + flat);
        double hills = straightExits(new FakeLand(3) {
            // Every street ends at a wall of 30 blocks, 12 blocks further on.
            @Override public Column column(int x, int z) {
                Cell cell = new Cell(Math.floorDiv(x, 34 * 16), Math.floorDiv(z, 34 * 16));
                Pos c = candidate(cell);
                int far = Math.max(Math.abs(x - c.x()), Math.abs(z - c.z()));
                int y = far >= 48 && far < 90 ? 100 : 70;
                return new Column(y, y);
            }
        });
        assertTrue(hills < flat, "with hills: " + hills);
    }
}
