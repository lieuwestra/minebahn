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
import static org.junit.jupiter.api.Assertions.assertFalse;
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

    // ---- fords and docks (decision D21) --------------------------------------------------------------------

    @Test
    void fordsAreOneBlockDeepAndWalkable() {
        int fords = 0, high = 0;
        for (long seed = 1; seed <= 4; seed++) {
            NetworkPlanner planner = new NetworkPlanner(new FakeLand(seed), Settings.DEFAULT);
            for (Road road : links(planner).parallelStream().map(planner::road).flatMap(Optional::stream).toList()) {
                assertWalkable(road.heights().all());
                List<Point> p = road.points();
                for (int i = 1; i < p.size(); i++) {
                    if (p.get(i).kind() != Kind.FORD) continue;
                    fords++;
                    assertTrue(p.get(i).y() >= FakeLand.SEA - 1, "bed at " + p.get(i));
                    if (p.get(i).y() > FakeLand.SEA - 1) high++; // a street so close that the road cannot get down in time
                }
            }
        }
        assertTrue(fords > 10 && high <= fords / 10, "ford points: " + fords + ", too high: " + high);
    }

    @Test
    void docksReachDeepWaterAtTheHeightOfTheRoad() {
        int docks = 0;
        Set<Integer> sizes = new LinkedHashSet<>();
        for (long seed = 1; seed <= 8; seed++) {
            FakeLand land = new FakeLand(seed);
            NetworkPlanner planner = new NetworkPlanner(land, Settings.DEFAULT);
            List<Road> roads = new ArrayList<>(links(planner).parallelStream().map(planner::road).flatMap(Optional::stream).toList());
            planner.villagesIn(-SIZE, -SIZE, SIZE, SIZE).forEach(v -> planner.dockRoad(v).ifPresent(roads::add));
            for (Road road : roads) for (Road.Dock dock : road.docks()) {
                docks++;
                Pier pier = dock.pier();
                sizes.add(pier.cells().size());
                assertEquals(FakeLand.SEA, pier.water());
                assertEquals(pier.height(), road.heightNear(dock.x(), dock.z(), 0.01), "road meets the deck");
                int x = (int) Math.floor(dock.x()), z = (int) Math.floor(dock.z());
                assertTrue(pier.cells().stream().anyMatch(c -> c.x() == x && c.z() == z), "starts at the end of the road");
                for (Pier.Cell c : pier.cells()) {
                    assertTrue(Math.max(Math.abs(c.x() - x), Math.abs(c.z() - z)) <= RoadIndex.MARGIN - 4, "within reach of the chunk lookup");
                    if (c.part() == Pier.Part.BOLLARD) assertTrue(land.column(c.x(), c.z()).waterDepth() >= 2);
                }
                assertTrue(pier.cells().stream().filter(c -> c.part() == Pier.Part.BOLLARD).count() >= 2);
            }
        }
        assertTrue(docks > 10, "docks: " + docks);
        assertTrue(sizes.size() > 1, "different shapes: " + sizes);
    }

    // ---- markers where no road is built (decision D22) ------------------------------------------------------

    @Test
    void markersStandAtBothEndsOfTheRoadAndLeadToTheOtherSide() {
        int beacons = 0, pillars = 0;
        List<Double> ends = new ArrayList<>();
        for (long seed = 1; seed <= 8; seed++) {
            NetworkPlanner planner = new NetworkPlanner(new FakeLand(seed), Settings.DEFAULT);
            List<Road> roads = links(planner).parallelStream().map(planner::road).flatMap(Optional::stream).toList();
            for (Road road : roads) {
                List<Marker> left = new ArrayList<>(road.markers());
                List<Point> p = road.points();
                for (Road.Section s : road.sections()) {
                    if (Road.built(s.kind())) continue;
                    List<Marker> own = road.markers(s);
                    left.removeAll(own);
                    boolean gap = s.kind() == Kind.GAP;
                    for (Marker m : own) {
                        assertEquals(gap ? Marker.Type.PILLAR : Marker.Type.BEACON, m.type());
                        int room = gap ? 2 : 1;
                        for (int at : new int[]{m.x(), m.z()}) assertTrue(Math.floorMod(at, 16) >= room && Math.floorMod(at, 16) <= 15 - room, "fits in its chunk: " + m);
                    }
                    if (gap) pillars += own.size(); else beacons += own.size();
                    double length = (s.to() - s.from() + 1) * Shaper.SPACING;
                    Point before = s.from() > 0 && Road.built(p.get(s.from() - 1).kind()) ? p.get(s.from() - 1) : null;
                    Point after = s.to() < p.size() - 1 && Road.built(p.get(s.to() + 1).kind()) ? p.get(s.to() + 1) : null;
                    if (own.isEmpty()) {
                        assertTrue(length <= (gap ? 16 : 128), "no markers over " + length + " blocks");
                        continue;
                    }
                    if (before != null) ends.add(far(before, own.getFirst()));
                    if (after != null) ends.add(far(after, own.getLast()));
                    // Lanterns between the ends stand on or a little beside a point of the route.
                    double limit = gap ? Settings.DEFAULT.lanternDistanceDense() + 5 * Shaper.SPACING + 14 : 192;
                    for (int i = 1; i < own.size(); i++) {
                        double apart = Math.hypot(own.get(i).x() - own.get(i - 1).x(), own.get(i).z() - own.get(i - 1).z());
                        assertTrue(apart <= limit, "too far apart: " + apart + " " + s);
                    }
                }
                assertEquals(List.of(), left, "markers where a road is built");
                // Never on a road, a pier or a house.
                for (Marker m : road.markers()) {
                    for (Road other : roads) for (Point q : other.points()) if (Road.built(q.kind())) assertTrue(far(q, m) >= 3.5, m + " on the road at " + q);
                    for (Road.Dock dock : road.docks()) for (Pier.Cell c : dock.pier().cells()) assertTrue(Math.max(Math.abs(c.x() - m.x()), Math.abs(c.z() - m.z())) > 1, m + " on a pier");
                    for (dev.minebahn.terrain.TerrainOracle.Box house : planner.villagePieces(road)) assertFalse(house.near(m.x() + 0.5, m.z() + 0.5, 1.5), m + " at a house");
                }
            }
        }
        assertTrue(beacons > 0 && pillars > 20, "beacons " + beacons + ", pillars " + pillars);
        ends.sort(null);
        assertTrue(ends.size() > 20 && ends.get(ends.size() * 9 / 10) < 8 && ends.getLast() < 14, "from a road to its marker: " + ends);
    }

    private static double far(Point p, Marker m) {
        return Math.hypot(m.x() + 0.5 - p.x(), m.z() + 0.5 - p.z());
    }

    /** Markers of a route through land without houses or other roads. */
    private static List<Marker> markers(List<Point> points, FakeLand land) {
        return new MarkerPlanner(points, List.of(), List.of(), (x, z) -> true, land, Settings.DEFAULT).plan();
    }

    /** A straight crossing {@code width} blocks wide, from a shore with a road to one with a road or a jungle. */
    private static List<Marker> beacons(int width, FakeLand land, Kind end) {
        List<Point> points = new ArrayList<>();
        for (int x = -40; x <= width + 40; x += 4) {
            points.add(new Point(x + 0.5, 0.5, FakeLand.SEA, FakeLand.SEA, x <= 0 ? Kind.ROAD : x < width ? Kind.FERRY : end));
        }
        return markers(points, land).stream().filter(m -> m.type() == Marker.Type.BEACON).toList();
    }

    /** Sea, with land of the same height before 0 and behind {@code width}. */
    private static FakeLand sea(int width) {
        return new FakeLand(1) {
            @Override public Column column(int x, int z) { return x <= 0 || x >= width ? new Column(SEA, SEA) : new Column(SEA - 20, SEA); }
        };
    }

    @Test
    void openWaterGetsAsFewBeaconsAsCanBeSeenFromEachOther() {
        int[][] widths = {{60, 0}, {124, 0}, {160, 2}, {200, 3}, {400, 4}, {1000, 7}};
        for (int[] w : widths) {
            List<Marker> all = beacons(w[0], sea(w[0]), Kind.ROAD);
            assertEquals(w[1], all.size(), "over " + w[0] + " blocks");
            if (all.isEmpty()) continue;
            // The first and last stand on the shore, right beside the end of the road.
            for (Marker m : List.of(all.getFirst(), all.getLast())) {
                int end = m == all.getFirst() ? 0 : w[0];
                assertTrue(Math.hypot(m.x() - end, m.z()) < 6 && (m.x() <= 0 || m.x() >= w[0]), "not at the end of the road: " + m);
            }
        }
        // A lantern on the shore of a jungle is harder to see than a fire, so the last beacon is closer to it.
        List<Marker> jungle = beacons(600, sea(600), Kind.GAP);
        int last = 600 - jungle.getLast().x(), between = jungle.getLast().x() - jungle.get(jungle.size() - 2).x();
        assertTrue(last > 60 && last < between, last + " to the shore, " + between + " between beacons");

        FakeLand island = new FakeLand(1) {
            @Override public Column column(int x, int z) { return x > 480 && x < 500 ? new Column(80, 80) : new Column(SEA - 20, SEA); }
        };
        assertEquals(7, beacons(1000, island, Kind.ROAD).size(), "more would not help on a route over an island");

        // Around a headland: 300 blocks east, then 700 south.
        FakeLand headland = new FakeLand(1) {
            @Override public Column column(int x, int z) { return x < 290 && z > 10 ? new Column(80, 80) : new Column(SEA - 20, SEA); }
        };
        List<Point> points = new ArrayList<>();
        for (int k = 0; k <= 1000; k += 4) {
            points.add(new Point(Math.min(k, 300) + 0.5, Math.max(0, k - 300) + 0.5, FakeLand.SEA, FakeLand.SEA, k == 0 || k == 1000 ? Kind.ROAD : Kind.FERRY));
        }
        List<Marker> around = markers(points, headland);
        assertTrue(around.size() > 7 && around.size() <= 1000 / 64 + 1, "beacons: " + around.size());
        assertTrue(around.stream().anyMatch(m -> m.x() > 290 && m.z() < 10), "one at the corner: " + around);
    }

    @Test
    void beaconsStayOutOfTheWayOfBoats() {
        // The road ends on a spit three blocks wide, so there is no room for a beacon on land beside it.
        FakeLand spit = new FakeLand(1) {
            @Override public Column column(int x, int z) { return x <= 0 && Math.abs(z) <= 1 ? new Column(SEA, SEA) : new Column(SEA - 20, SEA); }
            @Override public String biome(int x, int y, int z) { return "minecraft:ocean"; }
        };
        List<Point> points = new ArrayList<>();
        for (int x = -40; x <= 400; x += 4) {
            points.add(new Point(x + 0.5, 0.5, FakeLand.SEA, FakeLand.SEA + 0.5, x <= 0 ? Kind.ROAD : Kind.FERRY));
        }
        List<Road.Dock> docks = Shaper.docks(points, spit, Settings.DEFAULT);
        assertEquals(1, docks.size());
        Marker first = new MarkerPlanner(points, docks, List.of(), (x, z) -> true, spit, Settings.DEFAULT).plan().getFirst();
        int end = docks.getFirst().pier().cells().stream().mapToInt(Pier.Cell::x).max().orElseThrow();
        assertTrue(Math.hypot(first.x(), first.z()) < 10, "at the end of the road: " + first);
        assertTrue(Math.abs(first.z()) >= 4 || first.x() > end + 6, "in front of or on the pier, which ends at " + end + ": " + first);
    }

    @Test
    void shortGapsNeedNoMarkersAndLongerOnesGetTwo() {
        FakeLand land = new FakeLand(1) {
            @Override public Column column(int x, int z) { return new Column(70, 70); }
            @Override public String biome(int x, int y, int z) { return "minecraft:swamp"; }
        };
        // Blocks between the last point of one road and the first of the next.
        int[][] gaps = {{8, 0}, {20, 0}, {24, 2}, {48, 2}, {60, 3}, {150, 5}};
        for (int[] gap : gaps) {
            List<Point> points = new ArrayList<>();
            for (int x = -40; x <= gap[0] + 40; x += 4) {
                points.add(new Point(x + 0.5, 0.5, 70, 70, x <= 0 || x >= gap[0] ? Kind.ROAD : Kind.GAP));
            }
            List<Marker> all = markers(points, land);
            assertEquals(gap[1], all.size(), "over " + gap[0] + " blocks: " + all);
            if (!all.isEmpty()) {
                assertTrue(all.getFirst().x() > 0 && all.getFirst().x() <= 7 && Math.abs(all.getFirst().z()) <= 4, "ahead of the road: " + all.getFirst());
                assertTrue(all.getLast().x() < gap[0] && all.getLast().x() >= gap[0] - 7, "before the next road: " + all.getLast());
            }
        }
    }

    @Test
    void lanternsAvoidHolesAndSteepPlaces() {
        // A jungle with a hole of 24 blocks across, and a cliff.
        FakeLand land = new FakeLand(1) {
            @Override public Column column(int x, int z) {
                int y = x > 100 && x < 124 ? 30 : x > 200 ? 90 : 70;
                return new Column(y, y);
            }
            @Override public String biome(int x, int y, int z) { return y < 40 ? "minecraft:dripstone_caves" : "minecraft:jungle"; }
        };
        List<Point> points = new ArrayList<>();
        for (int x = 0; x <= 320; x += 4) {
            int y = land.column(x, 0).surfaceY();
            points.add(new Point(x + 0.5, 0.5, y, y, x == 0 || x == 320 ? Kind.ROAD : Kind.GAP));
        }
        List<Marker> markers = markers(points, land);
        assertTrue(markers.size() > 14, "markers: " + markers.size());
        for (Marker m : markers) {
            assertTrue(m.x() <= 100 || m.x() >= 124, "in the hole: " + m);
            assertTrue(m.x() < 199 || m.x() > 202, "at the cliff: " + m);
            assertEquals(land.column(m.x(), m.z()).surfaceY(), m.ground());
        }
    }

    @Test
    void everyMarkerIsBuiltByExactlyOneChunk() {
        NetworkPlanner planner = new NetworkPlanner(new FakeLand(5), Settings.DEFAULT);
        List<Throwable> errors = new ArrayList<>();
        RoadIndex index = new RoadIndex(planner, Runnable::run, (what, why) -> errors.add(why));
        List<Marker> markers = links(planner).stream().map(planner::road).flatMap(Optional::stream).flatMap(r -> r.markers().stream())
            .filter(m -> Math.abs(m.x()) < 1000 && Math.abs(m.z()) < 1000).toList();
        assertTrue(markers.size() > 5, "markers: " + markers.size());
        for (Marker m : markers) {
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                long found = index.at((m.x() >> 4) + dx, (m.z() >> 4) + dz).markers().stream().filter(m::equals).count();
                assertEquals(dx == 0 && dz == 0 ? 1 : 0, found, "at " + dx + " " + dz + " of " + m);
            }
        }
        assertEquals(List.of(), errors);
    }

    private static Settings settings(int maxLinkLength, int maxLinks, int ford, int ferry, int dock, int beacons, int lanterns, int denseLanterns) {
        Settings d = Settings.DEFAULT;
        return new Settings(maxLinkLength, maxLinks, d.waypointsAbove(), ford, ferry, dock, d.minPiece(), beacons, lanterns, denseLanterns, d.excludedBiomes());
    }

    /** The outermost values the config accepts must not break what holds for the standard ones. */
    @Test
    void theNetworkStaysSoundWithUnusualSettings() {
        List<Settings> unusual = List.of(settings(500, 1, 0, 0, 0, 48, 8, 8), settings(1500, 6, 96, 4000, 256, 512, 256, 256),
            settings(8000, 6, 48, 2000, 128, 192, 48, 16));
        for (Settings settings : unusual) {
            NetworkPlanner planner = new NetworkPlanner(new FakeLand(3), settings);
            List<Road> roads = new ArrayList<>(links(planner).parallelStream().map(planner::road).flatMap(Optional::stream).toList());
            planner.villagesIn(-SIZE, -SIZE, SIZE, SIZE).forEach(v -> planner.dockRoad(v).ifPresent(roads::add));
            for (Road road : roads) {
                assertWalkable(road.heights().all());
                for (int i = 0; i < road.points().size(); i += 9) {
                    Point p = road.points().get(i);
                    assertTrue(planner.roadsNear((int) Math.floor(p.x()), (int) Math.floor(p.z()), 16, 0).contains(road), "not found at " + p);
                }
            }
            assertNoCrossings(roads);
        }
    }

    /** Roads may only touch where one of them begins, which is how a side road leaves another one. Returns how often they do. */
    private static int assertNoCrossings(List<Road> roads) {
        int forks = 0;
        for (int k = 0; k < roads.size(); k++) {
            for (Road other : roads.subList(k + 1, roads.size())) {
                List<Point> a = roads.get(k).points(), b = other.points();
                for (int i = 1; i < a.size(); i++) for (int j = 1; j < b.size(); j++) {
                    if (Math.abs(a.get(i).x() - b.get(j).x()) > 10 || Math.abs(a.get(i).z() - b.get(j).z()) > 10) continue;
                    double[] at = NetworkPlanner.meeting(xz(a.get(i - 1)), xz(a.get(i)), xz(b.get(j - 1)), xz(b.get(j)));
                    if (at == null) continue;
                    assertTrue(List.of(a.getFirst(), a.getLast(), b.getFirst(), b.getLast()).stream().anyMatch(p -> Math.hypot(p.x() - at[0], p.z() - at[1]) < 0.01),
                        roads.get(k).link() + " crosses " + other.link());
                    forks++;
                }
            }
        }
        return forks;
    }

    @Test
    void roadsThatShareAStreetEndForkWithoutCrossing() {
        for (int ends = 1; ends <= 2; ends++) {
            int count = ends;
            NetworkPlanner planner = new NetworkPlanner(new FakeLand(3) {
                @Override public Optional<Village> village(Cell cell) {
                    return super.village(cell).map(v -> new Village(v.type(), v.chunkX(), v.chunkZ(), v.bounds(), v.pieces(), v.streetEnds().subList(0, count)));
                }
            }, settings(4000, 6, 48, 2000, 128, 192, 48, 16));
            int forks = assertNoCrossings(links(planner).parallelStream().map(planner::road).flatMap(Optional::stream).toList());
            assertTrue(forks > 5, "forks: " + forks);
        }
    }

    @Test
    void markersAndDocksCanBeSwitchedOff() {
        double ferries = 0;
        for (long seed = 1; seed <= 8; seed++) {
            NetworkPlanner planner = new NetworkPlanner(new FakeLand(seed), settings(4000, 3, 48, 2000, 0, 0, 0, 0));
            List<Road> roads = links(planner).parallelStream().map(planner::road).flatMap(Optional::stream).toList();
            assertTrue(roads.stream().anyMatch(r -> r.length(Kind.GAP) > 100));
            ferries += roads.stream().mapToDouble(r -> r.length(Kind.FERRY)).max().orElse(0);
            assertEquals(0, roads.stream().mapToInt(r -> r.markers().size()).sum());
            assertTrue(planner.villagesIn(-SIZE, -SIZE, SIZE, SIZE).stream().noneMatch(v -> planner.dockRoad(v).isPresent()));
        }
        assertTrue(ferries > 200, "ferries: " + ferries);
        // Without fords and ferries, no road crosses water at all.
        NetworkPlanner dry = new NetworkPlanner(new FakeLand(5), settings(4000, 3, 0, 0, 0, 0, 0, 0));
        List<Road> onLand = links(dry).parallelStream().map(dry::road).flatMap(Optional::stream).toList();
        assertTrue(!onLand.isEmpty() && onLand.stream().allMatch(r -> r.length(Kind.FORD) + r.length(Kind.FERRY) == 0));
        // Fords still work without ferries.
        NetworkPlanner fords = new NetworkPlanner(new FakeLand(5), settings(4000, 3, 48, 0, 0, 0, 0, 0));
        assertTrue(links(fords).parallelStream().map(fords::road).flatMap(Optional::stream).anyMatch(r -> r.length(Kind.FORD) > 0));
    }
}
