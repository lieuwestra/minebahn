package dev.minebahn.plan;

import dev.minebahn.plan.Road.Dock;
import dev.minebahn.plan.Road.Kind;
import dev.minebahn.plan.Road.Point;
import dev.minebahn.plan.RouteSearch.Area;
import dev.minebahn.plan.RouteSearch.Ground;
import dev.minebahn.plan.VillageGraph.Link;
import dev.minebahn.plan.VillageGraph.Node;
import dev.minebahn.terrain.TerrainOracle;
import dev.minebahn.terrain.TerrainOracle.Box;
import dev.minebahn.terrain.TerrainOracle.Cell;
import dev.minebahn.terrain.TerrainOracle.Column;
import dev.minebahn.terrain.TerrainOracle.Pos;
import dev.minebahn.terrain.TerrainOracle.StreetEnd;
import dev.minebahn.terrain.TerrainOracle.Village;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Plans the road network. Every answer is worked out from the terrain and settings alone and then remembered,
 * so results never depend on the order of questions. Thread safe.
 */
public final class NetworkPlanner {

    private static final double HOUSE_MARGIN = 2;
    private static final double STRUCTURE_MARGIN = 5;
    private static final int TILE = 128;
    /** Largest distance from a village's position to the edge of its layout. */
    private static final int VILLAGE_RADIUS = 180;
    /** Open land wanted in front of a street end; shorter distances are tried when the first finds nothing. */
    private static final int[] CLEAR_VIEW = {40, 20, 10};
    /** How far a road continues a street in a straight line, for each of the distances above. */
    private static final int[] STRAIGHT = {24, 12, 8};
    /** Land this much higher or lower in front of a street is a hill, which the road turns away from at once. */
    private static final int HILL = 8;
    /** Cost of leaving a street at a right angle, in blocks of road. Turning back costs twice as much. */
    private static final double TURN = 60;
    /** Cost of a street end that cannot be continued in a straight line at all. */
    private static final double CROOKED = 40;
    /** How far from its village a road may still run along the road it forks from. */
    private static final double FORK_RANGE = 200;

    private final TerrainOracle oracle;
    private final Settings settings;
    private final RouteStore store;
    private final AtomicInteger planned = new AtomicInteger();
    private final AtomicLong planningTime = new AtomicLong(), longest = new AtomicLong();
    private final Map<String, AtomicInteger> notes = new ConcurrentHashMap<>();

    private final Memo<Cell, Optional<Node>> villages;
    private final Memo<Node, Village> layouts;
    private final Memo<Node, List<Link>> neighbours;
    private final Memo<Link, Boolean> kept;
    private final Memo<Link, Land> lands;
    private final Memo<Node, Ground> grounds;
    private final Memo<Cell, List<Box>> structures;
    private final Memo<Link, Optional<Road>> roads;
    private final Memo<Node, Optional<Road>> dockRoads;

    public NetworkPlanner(TerrainOracle oracle, Settings settings) {
        this(oracle, settings, RouteStore.NONE);
    }

    public NetworkPlanner(TerrainOracle oracle, Settings settings, RouteStore store) {
        this.oracle = oracle;
        this.settings = settings;
        this.store = store;
        // The limits keep all of this together below about 150 MB, however far the world is explored.
        villages = new Memo<>(40_000, cell -> oracle.hasVillage(cell) ? Optional.of(node(oracle.candidate(cell))) : Optional.empty());
        layouts = new Memo<>(500, node -> store.village(node, () -> oracle.village(cellOf(node)).orElseThrow()));
        neighbours = new Memo<>(5_000, this::findNeighbours);
        kept = new Memo<>(10_000, this::shouldKeep);
        lands = new Memo<>(1_000, this::findLand);
        grounds = new Memo<>(100_000, this::findGround);
        structures = new Memo<>(5_000, this::findStructures);
        roads = new Memo<>(1_000, link -> store.road(link, () -> timed(() -> planRoad(link))));
        dockRoads = new Memo<>(1_000, node -> store.dockRoad(node, () -> timed(() -> planDockRoad(node))));
    }

    public Settings settings() {
        return settings;
    }

    private Optional<Road> timed(Supplier<Optional<Road>> plan) {
        long start = System.nanoTime();
        Optional<Road> road = plan.get();
        long time = System.nanoTime() - start;
        if (road.isPresent()) {
            planned.incrementAndGet();
        }
        planningTime.addAndGet(time);
        longest.accumulateAndGet(time, Math::max);
        return road;
    }

    /** What was planned since the start, without what came from the store. Times are in seconds. */
    public record Stats(int roads, double total, double longest) {}

    public Stats stats() {
        return new Stats(planned.get(), planningTime.get() / 1e9, longest.get() / 1e9);
    }

    // ---- network ------------------------------------------------------------------------------

    public List<Node> villagesIn(int minX, int minZ, int maxX, int maxZ) {
        int size = oracle.cellSizeChunks() * 16;
        List<Node> found = new ArrayList<>();
        for (int x = Math.floorDiv(minX, size); x <= Math.floorDiv(maxX, size); x++) {
            for (int z = Math.floorDiv(minZ, size); z <= Math.floorDiv(maxZ, size); z++) {
                villages.get(new Cell(x, z))
                    .filter(n -> n.x() >= minX && n.x() <= maxX && n.z() >= minZ && n.z() <= maxZ).ifPresent(found::add);
            }
        }
        return found;
    }

    private List<Node> villagesAround(double x, double z, double radius) {
        List<Node> found = villagesIn((int) Math.floor(x - radius), (int) Math.floor(z - radius),
            (int) Math.ceil(x + radius), (int) Math.ceil(z + radius));
        found.removeIf(n -> (n.x() - x) * (n.x() - x) + (n.z() - z) * (n.z() - z) > radius * radius);
        return found;
    }

    /** The links of a village, shortest first. */
    public List<Link> links(Node village) {
        return neighbours.get(village).stream().filter(kept::get).toList();
    }

    private List<Link> findNeighbours(Node village) {
        List<Link> near = villagesAround(village.x(), village.z(), settings.maxLinkLength()).stream()
            .filter(n -> !n.equals(village)).map(n -> new Link(village, n)).sorted(VillageGraph.BY_LENGTH).toList();
        List<Link> found = new ArrayList<>();
        for (Link link : near) {
            boolean blocked = false;
            for (Link other : near) {
                if (other.equals(link) || blocked) {
                    break;
                }
                blocked = VillageGraph.BY_LENGTH.compare(new Link(other.other(village), link.other(village)), link) < 0;
            }
            if (!blocked) {
                found.add(link);
            }
        }
        return found;
    }

    private boolean shouldKeep(Link link) {
        boolean surplus = neighbours.get(link.a()).indexOf(link) >= settings.maxLinksPerVillage()
            || neighbours.get(link.b()).indexOf(link) >= settings.maxLinksPerVillage();
        return !surplus || !VillageGraph.hasShorterDetour(link, neighbours::get);
    }

    private Land findLand(Link link) {
        double limit = limit(link), length = link.length();
        double reach = limit / 2 + Math.sqrt(limit * limit - length * length) / 2;
        double mx = (link.a().x() + link.b().x()) / 2.0, mz = (link.a().z() + link.b().z()) / 2.0;
        Set<Link> rivals = new LinkedHashSet<>();
        for (Node n : villagesAround(mx, mz, reach + settings.maxLinkLength() / 2.0)) {
            for (Link other : links(n)) {
                if (!other.equals(link) && VillageGraph.distanceSquared(other, mx, mz) <= reach * reach) {
                    rivals.add(other);
                }
            }
        }
        return new Land(link, List.copyOf(rivals));
    }

    /** Longest detour considered: the summed distance to both ends of a link. */
    private static double limit(Link link) {
        return link.length() * 1.3 + 200;
    }

    private static boolean inReach(Link link, double x, double z) {
        return distance(link.a(), x, z) + distance(link.b(), x, z) <= limit(link);
    }

    // ---- roads between villages ------------------------------------------------------------------

    /** The road for a link, or empty if no acceptable route exists. */
    public Optional<Road> road(Link link) {
        return roads.get(link);
    }

    /**
     * Where a road starts: exact points to begin with, followed by the grid point where the search takes over.
     *
     * @param straight how many blocks at the start must stay a straight line
     * @param dirX     direction of the street, or 0 0 where the road may leave in any direction
     * @param extra    cost of starting here and not somewhere else
     */
    private record Start(List<double[]> lead, Node grid, int straight, int dirX, int dirZ, double extra) {

        Start(double[] from, Node grid) {
            this(List.of(from), grid, 0, 0, 0, 0);
        }

        /** Extra cost of continuing towards a point. */
        double turn(Node next) {
            double dx = next.x() - grid.x(), dz = next.z() - grid.z();
            return extra + (dirX == 0 && dirZ == 0 ? 0 : TURN * (1 - (dx * dirX + dz * dirZ) / Math.sqrt(dx * dx + dz * dz)));
        }
    }

    private static RouteSearch.Bend bend(Map<Node, Start> from, Map<Node, Start> to) {
        return (a, b) -> (from.containsKey(a) ? from.get(a).turn(b) : 0) + (to.containsKey(b) ? to.get(b).turn(a) : 0);
    }

    private Optional<Road> planRoad(Link link) {
        Land land = lands.get(link);
        List<Box> houses = new ArrayList<>(layouts.get(link.a()).pieces());
        houses.addAll(layouts.get(link.b()).pieces());
        Area open = (x, z) -> free(houses, HOUSE_MARGIN, x, z) && clearOfStructures(x, z);
        Area area = (x, z) -> land.owns(x, z) && open.contains(x, z);

        List<Start> a = streetStarts(link, link.a(), area), b = streetStarts(link, link.b(), area);
        Road forkA = a.isEmpty() ? forkFrom(link, link.a()) : null;
        Road forkB = b.isEmpty() ? forkFrom(link, link.b()) : null;
        Map<Node, Start> startsA = starts(link, link.a(), a, forkA, area), startsB = starts(link, link.b(), b, forkB, area);
        if (startsA.isEmpty() || startsB.isEmpty()) {
            note("failed: no place to start");
            return Optional.empty();
        }
        Area nearA = forkArea(forkA, link.a()), nearB = forkArea(forkB, link.b());
        Area whole = (x, z) -> open.contains(x, z)
            && (land.owns(x, z) || nearA.contains(x, z) || nearB.contains(x, z));

        List<Node> path = null;
        List<Node> stops = link.length() > settings.waypointsAbove() ? waypoints(link, area) : List.of();
        if (!stops.isEmpty()) {
            path = searchPieces(link, stops, startsA, startsB, whole);
            note(path == null ? "waypoints: no route, planned directly" : "waypoints: used");
        }
        if (path == null) {
            path = RouteSearch.find(grounds::get, startsA.keySet(), startsB.keySet(), link.b(),
                (x, z) -> inReach(link, x, z) && land.owns(x, z), (x, z) -> inReach(link, x, z) && whole.contains(x, z), bend(startsA, startsB));
        }
        if (path == null) {
            // The best street ends may be boxed in; allow every other one on this link's land.
            startsA = new TreeMap<>(startsA);
            startsB = new TreeMap<>(startsB);
            for (Start s : streetStarts(link, link.a(), CLEAR_VIEW.length - 1, area)) {
                startsA.putIfAbsent(s.grid(), s);
            }
            for (Start s : streetStarts(link, link.b(), CLEAR_VIEW.length - 1, area)) {
                startsB.putIfAbsent(s.grid(), s);
            }
            path = RouteSearch.find(grounds::get, startsA.keySet(), startsB.keySet(), link.b(),
                (x, z) -> inReach(link, x, z) && land.owns(x, z), (x, z) -> inReach(link, x, z) && whole.contains(x, z), bend(startsA, startsB));
            note(path == null ? "no route from any street end" : "route from a second-choice street end");
        }
        if (path == null) {
            note("failed: no route");
            return Optional.empty();
        }
        Start first = startsA.get(path.getFirst()), last = startsB.get(path.getLast());
        List<double[]> line = new ArrayList<>(first.lead());
        path.forEach(n -> line.add(new double[]{n.x(), n.z()}));
        line.addAll(last.lead().reversed());

        List<double[]> smooth = Shaper.smooth(line, whole, first.straight(), last.straight());
        if (forkA != null) {
            smooth = afterLastMeeting(smooth, List.of(forkA));
        }
        if (forkB != null) {
            smooth = afterLastMeeting(smooth.reversed(), List.of(forkB)).reversed();
        }
        List<Road> joined = java.util.stream.Stream.of(forkA, forkB).filter(java.util.Objects::nonNull).toList();
        Shaper.Line shaped = Shaper.build(smooth, oracle, settings, joined,
            List.of(layouts.get(link.a()), layouts.get(link.b())), null);
        if (shaped == null) {
            note("failed: ferry crossing too long");
            return Optional.empty();
        }
        List<Dock> docks = Shaper.docks(shaped.points(), oracle, settings);
        docks.forEach(d -> note("dock: built"));
        for (int i = 1; i < shaped.points().size(); i++) {
            Kind before = shaped.points().get(i - 1).kind(), after = shaped.points().get(i).kind();
            if (before != after && (before == Kind.FERRY || after == Kind.FERRY)) {
                note("dock: wanted");
            }
        }
        List<Marker> markers = new MarkerPlanner(shaped.points(), docks, joined,
            (x, z) -> free(houses, HOUSE_MARGIN + 1, x, z) && clearOfStructures(x, z), oracle, settings).plan();
        markers.forEach(m -> note("marker: " + m.type().name().toLowerCase(java.util.Locale.ROOT)));
        return Optional.of(new Road(link, null, shaped.points(), docks, shaped.heights(), markers));
    }

    /** Looks structures up in tiles, so only places a road might really go to cost time. */
    private boolean clearOfStructures(double x, double z) {
        return free(structures.get(new Cell(Math.floorDiv((int) Math.floor(x), TILE), Math.floorDiv((int) Math.floor(z), TILE))),
            STRUCTURE_MARGIN, x, z);
    }

    private List<Box> findStructures(Cell tile) {
        int margin = (int) STRUCTURE_MARGIN + 1;
        return oracle.obstacles(tile.x() * TILE - margin, tile.z() * TILE - margin,
            (tile.x() + 1) * TILE + margin, (tile.z() + 1) * TILE + margin);
    }

    /** The street ends on this link's own land with the most open land in front of them; the route search picks one. */
    private List<Start> streetStarts(Link link, Node village, Area area) {
        for (int view = 0; view < CLEAR_VIEW.length; view++) {
            List<Start> starts = streetStarts(link, village, view, area);
            if (!starts.isEmpty()) {
                return starts;
            }
        }
        return List.of();
    }

    /** All street ends on this link's own land, those towards the other village first. */
    private List<Start> streetStarts(Link link, Node village, int view, Area area) {
        Node other = link.other(village);
        double dx = (other.x() - village.x()) / link.length(), dz = (other.z() - village.z()) / link.length();
        Land land = lands.get(link);
        Area own = (x, z) -> land.owns(x, z) && clearOfStructures(x, z);
        return usableEnds(village, CLEAR_VIEW[view]).stream()
            .filter(e -> land.owns(e.pos().x() + 0.5, e.pos().z() + 0.5))
            .sorted(Comparator.comparingDouble((StreetEnd e) -> {
                double x = e.pos().x() - village.x(), z = e.pos().z() - village.z();
                double along = x * dx + z * dz, aside = Math.abs(x * dz - z * dx);
                return -(along - aside / 2 + 16 * (e.dirX() * dx + e.dirZ() * dz));
            }).thenComparing(e -> e.pos().x()).thenComparing(e -> e.pos().z()).thenComparing(e -> e.dirX()))
            .map(e -> lead(e, village, STRAIGHT[view], own, area)).flatMap(Optional::stream).toList();
    }

    /** Whether a road can get away from here, or is shut in between houses. */
    private static boolean hasRoom(Node start, Area area) {
        Set<Node> seen = new LinkedHashSet<>(Set.of(start));
        List<Node> queue = new ArrayList<>(seen);
        int step = RouteSearch.STEP;
        for (int i = 0; i < queue.size() && queue.size() < 60; i++) {
            Node at = queue.get(i);
            for (int[] d : new int[][]{{step, 0}, {-step, 0}, {0, step}, {0, -step}}) {
                Node next = new Node(at.x() + d[0], at.z() + d[1]);
                if (area.contains(next.x(), next.z()) && area.contains(at.x() + d[0] / 2.0, at.z() + d[1] / 2.0) && seen.add(next)) {
                    queue.add(next);
                }
            }
        }
        return queue.size() >= 60;
    }

    /** Street ends with this many blocks of open land in front of them. */
    private List<StreetEnd> usableEnds(Node village, int clear) {
        List<Box> pieces = layouts.get(village).pieces();
        return layouts.get(village).streetEnds().stream().filter(e -> {
            for (int k = 4; k <= clear; k += 2) {
                if (!free(pieces, 1, e.pos().x() + 0.5 + e.dirX() * k, e.pos().z() + 0.5 + e.dirZ() * k)) {
                    return false;
                }
            }
            return true;
        }).toList();
    }

    /** Continues a street in a straight line, unless that would run up or down a steep hill (decision D20). */
    private Optional<Start> lead(StreetEnd end, Node village, int straight, Area own, Area area) {
        double x = end.pos().x() + 0.5, z = end.pos().z() + 0.5;
        Village layout = layouts.get(village);
        int length = 0;
        for (int k = 4; k <= straight; k += 4) {
            double px = x + end.dirX() * k, pz = z + end.dirZ() * k;
            int height = oracle.column((int) Math.floor(px), (int) Math.floor(pz), layout).surfaceY();
            if (!own.contains(px, pz) || !free(layout.pieces(), 1, px, pz) || Math.abs(height - end.pos().y()) > HILL) {
                break;
            }
            length = k;
        }
        int out = Math.max(4, length), ahead = out + 16;
        boolean turn = length < Math.min(12, straight);
        double extra = CROOKED * (straight - length) / straight;
        double[] tip = {x + end.dirX() * out, z + end.dirZ() * out};
        return connect(tip, x + end.dirX() * ahead, z + end.dirZ() * ahead, layout.pieces(), area)
            .map(grid -> new Start(List.of(new double[]{x, z}, tip), grid, turn ? 0 : out, turn ? 0 : end.dirX(), turn ? 0 : end.dirZ(), extra));
    }

    /** The grid point closest to a wish that can be reached in a straight line without touching a house. */
    private Optional<Node> connect(double[] from, double wishX, double wishZ, List<Box> pieces, Area area) {
        Node middle = RouteSearch.snap(wishX, wishZ);
        List<Node> options = new ArrayList<>();
        for (int i = -2; i <= 2; i++) {
            for (int j = -2; j <= 2; j++) {
                options.add(new Node(middle.x() + i * RouteSearch.STEP, middle.z() + j * RouteSearch.STEP));
            }
        }
        options.sort(Comparator.comparingDouble((Node n) -> distance(n, wishX, wishZ)).thenComparing(n -> n));
        return options.stream().filter(n -> area.contains(n.x(), n.z()) && hasRoom(n, area)).filter(n -> {
            for (int k = 0; k <= 16; k++) {
                if (!free(pieces, 1, from[0] + (n.x() - from[0]) * k / 16, from[1] + (n.z() - from[1]) * k / 16)) {
                    return false;
                }
            }
            return true;
        }).findFirst();
    }

    /** The road to share a street end with: the one leaving most nearly in the same direction (decision D16). */
    private Road forkFrom(Link link, Node village) {
        Node to = link.other(village);
        return links(village).stream().filter(l -> !l.equals(link)).filter(this::hasOwnStreetEnds)
            .max(Comparator.comparingDouble(l -> {
                Node other = l.other(village);
                return ((double) (other.x() - village.x()) * (to.x() - village.x())
                    + (double) (other.z() - village.z()) * (to.z() - village.z())) / l.length();
            })).flatMap(roads::get).orElse(null);
    }

    /** Only such roads may be forked from, so that no two roads ever wait for each other. */
    private boolean hasOwnStreetEnds(Link link) {
        Land land = lands.get(link);
        List<Box> houses = new ArrayList<>(layouts.get(link.a()).pieces());
        houses.addAll(layouts.get(link.b()).pieces());
        Area area = (x, z) -> land.owns(x, z) && free(houses, HOUSE_MARGIN, x, z) && clearOfStructures(x, z);
        return !streetStarts(link, link.a(), area).isEmpty() && !streetStarts(link, link.b(), area).isEmpty();
    }

    private Area forkArea(Road fork, Node village) {
        if (fork == null) {
            return (x, z) -> false;
        }
        Land land = lands.get(fork.link());
        return (x, z) -> distance(village, x, z) <= FORK_RANGE && land.owns(x, z);
    }

    private Map<Node, Start> starts(Link link, Node village, List<Start> streets, Road fork, Area area) {
        if (!streets.isEmpty()) {
            Map<Node, Start> out = new TreeMap<>();
            streets.forEach(s -> out.putIfAbsent(s.grid(), s));
            return out;
        }
        if (fork != null) {
            note("start: forks from another road");
            return joints(List.of(fork), p -> distance(village, p.x(), p.z()) <= FORK_RANGE);
        }
        // No street end to use: begin at the edge of the village.
        note("start: village edge");
        Node other = link.other(village);
        double dx = (other.x() - village.x()) / link.length(), dz = (other.z() - village.z()) / link.length();
        List<Box> pieces = layouts.get(village).pieces();
        for (int k = 0; k < 200; k += 4) {
            double x = village.x() + dx * k, z = village.z() + dz * k;
            if (free(pieces, HOUSE_MARGIN, x, z) && free(pieces, HOUSE_MARGIN, x + dx * 16, z + dz * 16)) {
                double[] from = {x, z};
                Optional<Node> grid = connect(from, x + dx * 16, z + dz * 16, pieces, area);
                if (grid.isPresent()) {
                    return Map.of(grid.get(), new Start(from, grid.get()));
                }
            }
        }
        return Map.of();
    }

    /** Grid points beside existing roads where a side road can branch off. */
    private static Map<Node, Start> joints(Collection<Road> roads, java.util.function.Predicate<Point> where) {
        Map<Node, Start> out = new TreeMap<>();
        for (Road road : roads) {
            for (Point p : road.points()) {
                if (p.kind() == Kind.ROAD && where.test(p)) {
                    Node grid = RouteSearch.snap(p.x(), p.z());
                    out.putIfAbsent(grid, new Start(new double[]{p.x(), p.z()}, grid));
                }
            }
        }
        return out;
    }

    // ---- long links (decision D17) -----------------------------------------------------------------

    /** Failed village candidates to pass through, in order; empty if none are suitable. */
    private List<Node> waypoints(Link link, Area area) {
        double length = link.length(), side = Math.sqrt(limit(link) * limit(link) - length * length) / 2;
        int size = oracle.cellSizeChunks() * 16;
        List<Node> options = new ArrayList<>();
        for (int x = Math.floorDiv((int) (Math.min(link.a().x(), link.b().x()) - side), size);
             x <= Math.floorDiv((int) (Math.max(link.a().x(), link.b().x()) + side), size); x++) {
            for (int z = Math.floorDiv((int) (Math.min(link.a().z(), link.b().z()) - side), size);
                 z <= Math.floorDiv((int) (Math.max(link.a().z(), link.b().z()) + side), size); z++) {
                Cell cell = new Cell(x, z);
                if (villages.get(cell).isPresent()) {
                    continue;
                }
                Pos pos = oracle.candidate(cell);
                Node n = RouteSearch.snap(pos.x(), pos.z());
                if (distance(link.a(), n.x(), n.z()) + distance(link.b(), n.x(), n.z()) <= length * 1.12
                    && distance(link.a(), n.x(), n.z()) > 300 && distance(link.b(), n.x(), n.z()) > 300 && area.contains(n.x(), n.z())) {
                    Ground ground = grounds.get(n);
                    if (!ground.water() && !ground.excluded()) {
                        options.add(n);
                    }
                }
            }
        }
        double dx = (link.b().x() - link.a().x()) / length, dz = (link.b().z() - link.a().z()) / length;
        options.sort(Comparator.comparingDouble((Node n) -> n.x() * dx + n.z() * dz).thenComparing(n -> n));
        List<Node> all = new ArrayList<>(List.of(link.a()));
        all.addAll(options);
        all.add(link.b());
        // Cheapest chain from start to end. Squaring the hop length favours several short hops over one long one.
        double[] cost = new double[all.size()];
        int[] from = new int[all.size()];
        for (int i = 1; i < all.size(); i++) {
            cost[i] = Double.MAX_VALUE;
            for (int j = 0; j < i; j++) {
                double hop = Math.sqrt(VillageGraph.distanceSquared(all.get(i), all.get(j)));
                double total = cost[j] + hop + hop * hop / 5000;
                if (total < cost[i]) {
                    cost[i] = total;
                    from[i] = j;
                }
            }
        }
        List<Node> stops = new ArrayList<>();
        for (int i = from[all.size() - 1]; i != 0; i = from[i]) {
            stops.addFirst(all.get(i));
        }
        return stops;
    }

    private List<Node> searchPieces(Link link, List<Node> stops, Map<Node, Start> startsA, Map<Node, Start> startsB, Area area) {
        List<Link> pieces = new ArrayList<>();
        Node last = link.a();
        for (Node stop : stops) {
            pieces.add(new Link(last, stop));
            last = stop;
        }
        pieces.add(new Link(last, link.b()));
        List<Node> path = new ArrayList<>();
        for (int i = 0; i < pieces.size(); i++) {
            Link piece = pieces.get(i);
            Land land = new Land(piece, pieces.stream().filter(p -> !p.equals(piece)).toList());
            Area inside = (x, z) -> inReach(piece, x, z) && land.owns(x, z) && area.contains(x, z);
            Node goal = i < stops.size() ? stops.get(i) : link.b();
            List<Node> part = RouteSearch.find(grounds::get, i == 0 ? startsA.keySet() : Set.of(stops.get(i - 1)),
                i < stops.size() ? Set.of(goal) : startsB.keySet(), goal,
                (x, z) -> inReach(piece, x, z) && land.owns(x, z) && lands.get(link).owns(x, z), inside, bend(startsA, startsB));
            if (part == null) {
                return null;
            }
            path.addAll(i == 0 ? part : part.subList(1, part.size()));
        }
        return path;
    }

    // ---- lookup by place ---------------------------------------------------------------------------------

    /**
     * Every road that may come within {@code margin} blocks of a square. Can include a few that do not, never misses one.
     */
    public List<Road> roadsNear(int minX, int minZ, int size, int margin) {
        int cell = 16, from = -margin, cells = (size + 2 * margin + cell - 1) / cell;
        double half = cell * Math.sqrt(2) / 2, middle = size / 2.0, corner = (size / 2.0 + margin) * Math.sqrt(2);
        double reach = settings.maxLinkLength() * 0.65 + 100;
        Set<Link> near = new LinkedHashSet<>();
        Set<Link> found = new LinkedHashSet<>();
        List<Road> out = new ArrayList<>();
        for (Node v : villagesAround(minX + middle, minZ + middle, reach + corner)) {
            near.addAll(links(v));
            // Close to a village, roads may share a street end on each other's land.
            if (distance(v, minX + middle, minZ + middle) <= FORK_RANGE + corner) {
                found.addAll(links(v));
            }
            if (distance(v, minX + middle, minZ + middle) <= settings.villageDockDistance() + VILLAGE_RADIUS + corner) {
                dockRoad(v).ifPresent(out::add);
            }
        }
        // A road stays on its link's own land, so only links that can own part of the square matter.
        for (int i = 0; i < cells; i++) {
            for (int j = 0; j < cells; j++) {
                double x = minX + from + (i + 0.5) * cell, z = minZ + from + (j + 0.5) * cell;
                double nearest = near.stream().mapToDouble(l -> VillageGraph.distanceSquared(l, x, z)).min().orElse(0);
                for (Link link : near) {
                    if (Math.sqrt(VillageGraph.distanceSquared(link, x, z)) <= Math.sqrt(nearest) + 2 * half
                        && distance(link.a(), x, z) + distance(link.b(), x, z) <= limit(link) + 2 * half) {
                        found.add(link);
                    }
                }
            }
        }
        for (Link link : found) {
            road(link).ifPresent(out::add);
        }
        return out;
    }

    // ---- docks for villages near the ocean (decision D12) ---------------------------------------------

    /** The road from a village to its own ocean dock, if it is near an ocean and no ferry leaves from that shore. */
    public Optional<Road> dockRoad(Node village) {
        return dockRoads.get(village);
    }

    private Optional<Road> planDockRoad(Node village) {
        int reach = settings.villageDockDistance();
        if (reach == 0 || !oceanWithin(village, reach + VILLAGE_RADIUS)) {
            return Optional.empty(); // saves computing the layout, which is expensive
        }
        Village layout = layouts.get(village);
        Box bounds = layout.bounds();
        boolean ocean = false;
        for (int x = bounds.minX() - reach; x <= bounds.maxX() + reach && !ocean; x += RouteSearch.STEP) {
            for (int z = bounds.minZ() - reach; z <= bounds.maxZ() + reach && !ocean; z += RouteSearch.STEP) {
                ocean = isOcean(x, z);
            }
        }
        if (!ocean) {
            return Optional.empty();
        }
        List<Road> own = links(village).stream().map(roads::get).flatMap(Optional::stream).toList();
        for (Road road : own) {
            for (Dock dock : road.docks()) {
                if (bounds.near(dock.x(), dock.z(), reach) && isOcean(dock.x() + dock.dirX() * 24, dock.z() + dock.dirZ() * 24)) {
                    note("village dock: shared with a ferry");
                    return Optional.empty();
                }
            }
        }
        List<Link> mine = links(village);
        Set<Link> others = new LinkedHashSet<>();
        for (Node n : villagesAround(village.x(), village.z(), settings.maxLinkLength() / 2.0 + 1000)) {
            links(n).stream().filter(l -> !mine.contains(l)).forEach(others::add);
        }
        Area area = (x, z) -> {
            if (!bounds.near(x, z, reach) || !free(layout.pieces(), HOUSE_MARGIN, x, z) || !clearOfStructures(x, z)) {
                return false;
            }
            double here = distance(village, x, z);
            double nearest = mine.stream().mapToDouble(l -> VillageGraph.distanceSquared(l, x, z)).min().orElse(here * here);
            return others.stream().allMatch(l -> VillageGraph.distanceSquared(l, x, z) > nearest)
                && mine.stream().allMatch(l -> distance(l.other(village), x, z) > here);
        };
        Map<Node, Start> starts = new TreeMap<>(joints(own, p -> bounds.near(p.x(), p.z(), reach)));
        for (StreetEnd end : usableEnds(village, CLEAR_VIEW[0])) {
            lead(end, village, STRAIGHT[0], area, area).ifPresent(s -> starts.putIfAbsent(s.grid(), s));
        }
        List<Node> path = RouteSearch.search(grounds::get, starts.keySet(),
            n -> grounds.get(n).water() && isOcean(n.x(), n.z()), List.of(), area, RouteSearch.STEP, bend(starts, Map.of()));
        if (path == null) {
            note("village dock: ocean not reachable");
            return Optional.empty();
        }
        Start first = starts.get(path.getFirst());
        List<double[]> line = new ArrayList<>(first.lead());
        path.forEach(n -> line.add(new double[]{n.x(), n.z()}));
        List<double[]> smooth = afterLastMeeting(Shaper.smooth(line, area, first.straight(), 0), own);
        int shore = 0;
        while (shore < smooth.size() && !(column(smooth.get(shore)).water() && isOcean(smooth.get(shore)[0], smooth.get(shore)[1]))) {
            shore++;
        }
        // The shallows in front of a beach are not an ocean biome yet; go back to dry land.
        while (shore > 0 && shore < smooth.size() && column(smooth.get(shore - 1)).water()) {
            shore--;
        }
        if (shore < 2 || shore == smooth.size()) {
            note("village dock: no usable shore");
            return Optional.empty();
        }
        double[] water = smooth.get(shore);
        int level = column(water).surfaceY();
        Shaper.Line shaped = Shaper.build(smooth.subList(0, shore), oracle, settings, own, List.of(layout), level);
        if (shaped == null || shaped.points().getLast().kind() != Kind.ROAD) {
            note("village dock: no usable shore");
            return Optional.empty();
        }
        if (oracle.freezes((int) Math.floor(water[0]), level, (int) Math.floor(water[1]))) {
            note("village dock: frozen shore");
            return Optional.empty();
        }
        Dock dock = Shaper.dock(shaped.points(), shaped.points().size() - 1, -1, water[0], water[1], level, oracle, settings);
        if (dock == null) {
            note("village dock: no place for a pier");
            return Optional.empty();
        }
        note("village dock: built");
        return Optional.of(new Road(null, village, shaped.points(), List.of(dock), shaped.heights(), List.of()));
    }

    private boolean oceanWithin(Node village, int radius) {
        for (int dx = -radius; dx <= radius; dx += 2 * RouteSearch.STEP) {
            for (int dz = -radius; dz <= radius; dz += 2 * RouteSearch.STEP) {
                if (isOcean(village.x() + dx, village.z() + dz)) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isOcean(double x, double z) {
        return oracle.biome((int) Math.floor(x), 62, (int) Math.floor(z)).endsWith("ocean");
    }

    // ---- helpers ---------------------------------------------------------------------------------------

    /** Drops everything before the last place where a line touches one of the roads, so it joins instead of crossing. */
    private static List<double[]> afterLastMeeting(List<double[]> line, Collection<Road> roads) {
        for (int i = line.size() - 1; i > 0; i--) {
            for (Road road : roads) {
                for (int j = 1; j < road.points().size(); j++) {
                    Point p = road.points().get(j - 1), q = road.points().get(j);
                    double[] at = meeting(line.get(i - 1), line.get(i), new double[]{p.x(), p.z()}, new double[]{q.x(), q.z()});
                    if (at != null) {
                        List<double[]> out = new ArrayList<>(List.of(at));
                        out.addAll(line.subList(i, line.size()));
                        return out;
                    }
                }
            }
        }
        return line;
    }

    /** Where two line pieces cross, or null. */
    static double[] meeting(double[] a, double[] b, double[] c, double[] d) {
        double rx = b[0] - a[0], rz = b[1] - a[1], sx = d[0] - c[0], sz = d[1] - c[1];
        double cross = rx * sz - rz * sx;
        if (cross == 0) {
            return null;
        }
        double t = ((c[0] - a[0]) * sz - (c[1] - a[1]) * sx) / cross, u = ((c[0] - a[0]) * rz - (c[1] - a[1]) * rx) / cross;
        return t >= 0 && t <= 1 && u >= 0 && u <= 1 ? new double[]{a[0] + t * rx, a[1] + t * rz} : null;
    }

    private Ground findGround(Node n) {
        Column column = oracle.column(n.x(), n.z());
        return new Ground(column.surfaceY(), column.water(),
            settings.excludedBiomes().contains(oracle.biome(n.x(), column.surfaceY(), n.z())));
    }

    private Column column(double[] at) {
        return oracle.column((int) Math.floor(at[0]), (int) Math.floor(at[1]));
    }

    private static boolean free(List<Box> boxes, double margin, double x, double z) {
        for (Box box : boxes) {
            if (box.near(x, z, margin)) {
                return false;
            }
        }
        return true;
    }

    private static double distance(Node n, double x, double z) {
        return Math.sqrt((n.x() - x) * (n.x() - x) + (n.z() - z) * (n.z() - z));
    }

    private static Node node(Pos pos) {
        return new Node(pos.x(), pos.z());
    }

    private Cell cellOf(Node village) {
        int size = oracle.cellSizeChunks() * 16;
        return new Cell(Math.floorDiv(village.x(), size), Math.floorDiv(village.z(), size));
    }

    /** Buildings and streets of the villages a road belongs to. */
    public List<Box> villagePieces(Road road) {
        if (road.link() == null) {
            return layouts.get(road.village()).pieces();
        }
        List<Box> pieces = new ArrayList<>(layouts.get(road.link().a()).pieces());
        pieces.addAll(layouts.get(road.link().b()).pieces());
        return pieces;
    }

    /** The layout of a village in the network. */
    public Village layout(Node village) {
        return layouts.get(village);
    }

    private void note(String what) {
        notes.computeIfAbsent(what, k -> new AtomicInteger()).incrementAndGet();
    }

    /** Counters for diagnostics. */
    public Map<String, Integer> notes() {
        Map<String, Integer> out = new TreeMap<>();
        notes.forEach((k, v) -> out.put(k, v.get()));
        out.put("height lookups for routes", grounds.size());
        return out;
    }
}
