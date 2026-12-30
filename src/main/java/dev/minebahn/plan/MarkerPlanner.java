package dev.minebahn.plan;

import dev.minebahn.plan.Marker.Type;
import dev.minebahn.plan.Road.Dock;
import dev.minebahn.plan.Road.Kind;
import dev.minebahn.plan.Road.Point;
import dev.minebahn.plan.Road.Section;
import dev.minebahn.plan.RouteSearch.Area;
import dev.minebahn.terrain.TerrainOracle;
import dev.minebahn.terrain.TerrainOracle.Column;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IntSummaryStatistics;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Finds the places of the markers along one route (decision D22). Every stretch without a road has one directly at both
 * ends of the road, and as many in between as are needed to see the next one.
 */
final class MarkerPlanner {

    /** A beacon stays this far away from the border of its chunk, so that one chunk can build all of it. */
    private static final int BEACON_ROOM = 1;
    /** Room for a lantern and the plants cleared around it. */
    private static final int LANTERN_ROOM = 2;

    /** Closest to the middle of a road: half its width with the ragged edge, and the foot of the marker. */
    private static final double BESIDE_ROAD = 3.6;
    /** A marker leaves one block free beside a pier. */
    private static final int BESIDE_PIER = 3;
    /** And this many more in front of it. */
    private static final int LAUNCH = 5;
    /** Furthest from the end of a road. Nearly all stand much closer. */
    private static final int END_REACH = 12;
    /** At the end of a road, uneven ground or deep water counts as this many blocks further away. */
    private static final double UNEVEN = 4;
    /** The same for a beacon that would stand in the water and not on the shore. */
    private static final double AFLOAT = 4;
    /** Over a gap of at most this many blocks, players see where the road goes on. */
    private static final int IN_SIGHT = 16;
    /** On a strip of land shorter than this between water and a road, one marker is enough. */
    private static final int STRIP = 12;

    /** A lantern may stand this far beside the route to find level ground. */
    private static final int ASIDE = 6;
    /** If that is not enough, it may move this many points along the route. */
    private static final int ALONG = 2;
    /** Ground this much lower than usual within {@link #AROUND} points is a hole, such as a cave opening. */
    private static final int HOLE = 8;
    private static final int AROUND = 12;

    /** Closer together than this, more beacons do not help to look around a corner. */
    private static final int MIN_BEACON_DISTANCE = 64;
    /** Land at least this far above the water hides a beacon. */
    private static final int HIDES = 4;
    /** Distance between the places looked at between two beacons. */
    private static final int LOOK = 16;
    /** A beacon on the shore is made of the same wood as one this many points out on the water. */
    private static final int OFFSHORE = 8;
    /** A lantern at a landing in a jungle or swamp is harder to see than a fire, so the next beacon is this much closer. */
    private static final double TO_LANDING = 2 / 3.0;

    private final List<Point> points;
    private final List<Section> sections;
    private final List<Dock> docks;
    private final List<Road> others;
    private final Area free;
    private final TerrainOracle oracle;
    private final Settings settings;
    private final List<Marker> out = new ArrayList<>();

    /**
     * @param others roads that this one was joined to
     * @param free   where a marker does not touch a house or another structure
     */
    MarkerPlanner(List<Point> points, List<Dock> docks, List<Road> others, Area free, TerrainOracle oracle, Settings settings) {
        this.points = points;
        this.sections = Road.sections(points);
        this.docks = docks;
        this.others = others;
        this.free = free;
        this.oracle = oracle;
        this.settings = settings;
    }

    /** All markers, in the order of the route. */
    List<Marker> plan() {
        for (int i = 0; i < sections.size(); i++) {
            switch (sections.get(i).kind()) {
                case FERRY, ICE -> beacons(sections.get(i), is(i - 1, Kind.GAP), is(i + 1, Kind.GAP));
                case GAP -> lanterns(sections.get(i), is(i - 1, Kind.FERRY) || is(i - 1, Kind.ICE), is(i + 1, Kind.FERRY) || is(i + 1, Kind.ICE));
                default -> { }
            }
        }
        return List.copyOf(out);
    }

    private boolean is(int section, Kind kind) {
        return section >= 0 && section < sections.size() && sections.get(section).kind() == kind;
    }

    private void add(Marker marker) {
        if (marker != null) {
            out.add(marker);
        }
    }

    // ---- at the end of a road --------------------------------------------------------------------------------

    /**
     * The best place directly at the end of the road.
     *
     * @param at    the last point of the road
     * @param ahead the point after it, where nothing is built
     * @return null if everything around is taken
     */
    private Marker atRoad(int at, int ahead, Type type, String biome) {
        Point end = points.get(at), next = points.get(Math.min(ahead, points.size() - 1));
        double wishX = end.x(), wishZ = end.z();
        if (type != Type.BEACON) {
            // Right ahead of the road. A beacon stands beside it, because there is a dock or open water ahead.
            double dx = next.x() - end.x(), dz = next.z() - end.z(), length = Math.max(0.01, Math.sqrt(dx * dx + dz * dz));
            wishX += dx / length * BESIDE_ROAD;
            wishZ += dz / length * BESIDE_ROAD;
        }
        int room = type == Type.BEACON ? BEACON_ROOM : LANTERN_ROOM;
        List<double[]> built = roadsAround(end);
        List<Place> places = new ArrayList<>();
        for (int x = (int) Math.floor(end.x()) - END_REACH; x <= end.x() + END_REACH; x++) {
            for (int z = (int) Math.floor(end.z()) - END_REACH; z <= end.z() + END_REACH; z++) {
                if (room(x, room) == x && room(z, room) == z) {
                    places.add(new Place(x, z, Math.hypot(x + 0.5 - wishX, z + 0.5 - wishZ)));
                }
            }
        }
        places.sort(Comparator.comparingDouble(Place::far)); // equals keep their order
        Place best = null;
        int height = 0;
        double least = Double.MAX_VALUE;
        for (Place p : places) {
            if (p.far >= least) {
                break;
            }
            if (!clearOf(built, p) || !free.contains(p.x + 0.5, p.z + 0.5)) {
                continue;
            }
            Column column = oracle.column(p.x, p.z);
            double off = Math.abs(column.surfaceY() - end.y());
            if (column.surfaceY() < end.y() - HOLE) {
                continue;
            }
            double cost = p.far + Math.max(0, off - 1) + (type == Type.BEACON && column.water() ? AFLOAT : 0);
            if (cost < least) {
                cost += level(p.x, p.z) || type == Type.BEACON && column.water() ? 0 : UNEVEN;
            }
            if (cost < least) {
                least = cost;
                best = p;
                height = column.surfaceY();
            }
        }
        return best == null ? null : marker(at, best.x, best.z, height, type, biome);
    }

    private record Place(int x, int z, double far) {}

    /** The parts of all roads that come close to the end of this one, as x and z of both ends. */
    private List<double[]> roadsAround(Point end) {
        List<double[]> near = new ArrayList<>();
        near.add(new double[]{end.x(), end.z(), end.x(), end.z()});
        List<List<Point>> roads = new ArrayList<>(List.of(points));
        others.forEach(r -> roads.add(r.points()));
        for (List<Point> road : roads) {
            for (int i = 0; i < road.size(); i++) {
                Point a = road.get(i), b = i + 1 < road.size() && Road.built(road.get(i + 1).kind()) ? road.get(i + 1) : a;
                if (Road.built(a.kind()) && Math.abs(a.x() - end.x()) < 2 * END_REACH && Math.abs(a.z() - end.z()) < 2 * END_REACH) {
                    near.add(new double[]{a.x(), a.z(), b.x(), b.z()});
                }
            }
        }
        return near;
    }

    private boolean clearOf(List<double[]> roads, Place p) {
        for (double[] r : roads) {
            double dx = r[2] - r[0], dz = r[3] - r[1], x = p.x + 0.5 - r[0], z = p.z + 0.5 - r[1], length = dx * dx + dz * dz;
            double t = length == 0 ? 0 : Math.clamp((x * dx + z * dz) / length, 0, 1);
            if (Math.hypot(x - t * dx, z - t * dz) < BESIDE_ROAD) {
                return false;
            }
        }
        return Stream.concat(docks.stream(), others.stream().flatMap(r -> r.docks().stream())).noneMatch(d -> blocks(p, d));
    }

    /** Whether a marker would touch the pier, or stand in the way of boats in front of it. */
    private static boolean blocks(Place p, Dock dock) {
        int x = (int) Math.floor(dock.x()), z = (int) Math.floor(dock.z());
        IntSummaryStatistics alongX = dock.pier().cells().stream().mapToInt(c -> c.x() - x).summaryStatistics();
        IntSummaryStatistics alongZ = dock.pier().cells().stream().mapToInt(c -> c.z() - z).summaryStatistics();
        int west = -alongX.getMin(), east = alongX.getMax(), north = -alongZ.getMin(), south = alongZ.getMax();
        int length = Math.max(Math.max(west, east), Math.max(north, south)); // a pier begins at the dock, so it is longest to one side
        return p.x - x > -west - BESIDE_PIER - (west == length ? LAUNCH : 0) && p.x - x < east + BESIDE_PIER + (east == length ? LAUNCH : 0)
            && p.z - z > -north - BESIDE_PIER - (north == length ? LAUNCH : 0) && p.z - z < south + BESIDE_PIER + (south == length ? LAUNCH : 0);
    }

    // ---- water and ice ---------------------------------------------------------------------------------------

    /** As few beacons as possible, evenly spread, such that each can be seen from the one before it where possible. */
    private void beacons(Section s, boolean startsAtLanding, boolean endsAtLanding) {
        if (settings.beaconDistance() == 0) {
            return;
        }
        int from = Math.max(0, s.from() - 1), to = Math.min(points.size() - 1, s.to() + 1);
        // Icebergs, which are not part of the predicted land, block the view.
        boolean icebergs = IntStream.rangeClosed(s.from(), s.to()).filter(i -> biome(points.get(i)).contains("frozen_ocean")).count() * 4 > s.to() - s.from() + 1;
        double length = (to - from) * Shaper.SPACING, most = settings.beaconDistance() / (icebergs ? 2.0 : 1) - 2 * BEACON_ROOM;
        if (length <= most * TO_LANDING) {
            return; // the other side is in sight
        }
        double before = startsAtLanding ? TO_LANDING : 0, after = endsAtLanding ? TO_LANDING : 0;
        int fewest = Math.max(startsAtLanding || endsAtLanding ? 1 : 2, (int) Math.ceil(length / most - before - after) + 1);
        int water = points.get(s.from()).ground();
        List<Integer> places = spread(from, to, fewest, before, after);
        // More beacons only where that helps: around a headland it does, on a route right past an island it may not.
        for (int count = fewest + 1, hidden = hidden(places, water); hidden > 0 && length / count >= MIN_BEACON_DISTANCE; count++) {
            List<Integer> more = spread(from, to, count, before, after);
            int left = hidden(more, water);
            if (left < hidden) {
                hidden = left;
                places = more;
            }
        }
        for (int at : places) {
            if (at == from) {
                add(startsAtLanding ? null : atRoad(at, s.from(), Type.BEACON, biome(points.get(Math.min(s.from() + OFFSHORE, (s.from() + s.to()) / 2)))));
            } else if (at == to) {
                add(endsAtLanding ? null : atRoad(at, s.to(), Type.BEACON, biome(points.get(Math.max(s.to() - OFFSHORE, (s.from() + s.to()) / 2)))));
            } else {
                Point p = points.get(at);
                add(marker(at, room((int) Math.floor(p.x()), BEACON_ROOM), room((int) Math.floor(p.z()), BEACON_ROOM), p.ground(), Type.BEACON, biome(p)));
            }
        }
    }

    /**
     * Both ends with beacons in between, as points of the route.
     *
     * @param count  number of beacons, with those at the end of a road
     * @param before from the start to the first beacon, as a part of the distance between two; 0 if it stands right there
     */
    private static List<Integer> spread(int from, int to, int count, double before, double after) {
        List<Integer> places = new ArrayList<>(List.of(from));
        double part = (to - from) / (count - 1 + before + after);
        for (int k = 0; k < count; k++) {
            int at = from + (int) Math.round(part * (before + k));
            if (at > from && at < to) {
                places.add(at);
            }
        }
        places.add(to);
        return places;
    }

    /** How often land stands between two neighbouring places. */
    private int hidden(List<Integer> places, int water) {
        int found = 0;
        for (int i = 1; i < places.size(); i++) {
            Point a = points.get(places.get(i - 1)), b = points.get(places.get(i));
            double dx = b.x() - a.x(), dz = b.z() - a.z();
            int steps = (int) (Math.sqrt(dx * dx + dz * dz) / LOOK);
            for (int k = 1; k < steps; k++) {
                Column column = oracle.column((int) Math.floor(a.x() + dx * k / steps), (int) Math.floor(a.z() + dz * k / steps));
                if (column.surfaceY() >= water + HIDES) {
                    found++;
                    break;
                }
            }
        }
        return found;
    }

    // ---- jungle and swamp ------------------------------------------------------------------------------------

    /** Lanterns through a jungle or swamp; closer together where trees block the view. */
    private void lanterns(Section s, boolean startsAtWater, boolean endsAtWater) {
        int n = s.to() - s.from() + 1;
        if (n * Shaper.SPACING <= IN_SIGHT && !startsAtWater && !endsAtWater) {
            return;
        }
        boolean wide = n * Shaper.SPACING >= STRIP;
        String[] biomes = new String[n];
        double[] parts = new double[n + 1]; // how many distances between markers lie before each point
        String excluded = null;
        for (int i = 0; i < n; i++) {
            String here = biome(points.get(s.from() + i));
            // A stream or a clearing in the middle of a jungle gets the same markers as the jungle.
            excluded = settings.excludedBiomes().contains(here) || excluded == null ? here : excluded;
            biomes[i] = excluded;
            parts[i + 1] = parts[i] + (distance(excluded) == 0 ? 0 : (double) Shaper.SPACING / distance(excluded));
        }
        if (distance(biomes[0]) > 0) {
            // There is no dock at a landing in a jungle or swamp, so a marker stands at the shore.
            add(startsAtWater ? wide || endsAtWater ? lantern(s, s.from(), biomes[0]) : null : atRoad(Math.max(0, s.from() - 1), Math.max(1, s.from()), type(biomes[0]), biomes[0]));
        }
        int count = (int) Math.ceil(parts[n]);
        for (int k = 1, i = 0; k < count; k++) {
            while (parts[i + 1] < parts[n] * k / count) {
                i++;
            }
            add(lantern(s, s.from() + i, biomes[i]));
        }
        if (distance(biomes[n - 1]) > 0) {
            int last = points.size() - 1;
            add(endsAtWater ? wide ? lantern(s, s.to(), biomes[n - 1]) : null : atRoad(Math.min(last, s.to() + 1), Math.min(last - 1, s.to()), type(biomes[n - 1]), biomes[n - 1]));
        }
    }

    private static Type type(String biome) {
        return biome.contains("jungle") ? Type.PILLAR : Type.POST;
    }

    /**
     * The marker stands on the place closest to the route that is level and not in deep water or a hole.
     * Null if there is only a hole: nobody would see it there.
     */
    private Marker lantern(Section s, int wish, String biome) {
        int[] near = IntStream.rangeClosed(Math.max(s.from(), wish - AROUND), Math.min(s.to(), wish + AROUND)).map(i -> points.get(i).ground()).sorted().toArray();
        int hole = near[near.length / 2] - HOLE;
        for (int k = 0; k <= 2 * ALONG; k++) {
            int at = wish + (k % 2 == 0 ? -k / 2 : (k + 1) / 2);
            if (at < s.from() || at > s.to()) {
                continue;
            }
            int[] best = place(points.get(at), hole);
            if (best != null) {
                return marker(at, best[0], best[1], best[2], type(biome), biome);
            }
        }
        int x = room((int) Math.floor(points.get(wish).x()), LANTERN_ROOM), z = room((int) Math.floor(points.get(wish).z()), LANTERN_ROOM);
        int ground = oracle.column(x, z).surfaceY();
        return ground < hole ? null : marker(wish, x, z, ground, type(biome), biome);
    }

    /** Level ground beside one point of the route, with its height; or null. */
    private int[] place(Point point, int hole) {
        int x = (int) Math.floor(point.x()), z = (int) Math.floor(point.z());
        List<int[]> places = new ArrayList<>();
        for (int dx = -ASIDE; dx <= ASIDE; dx += 2) {
            for (int dz = -ASIDE; dz <= ASIDE; dz += 2) {
                if (room(x + dx, LANTERN_ROOM) == x + dx && room(z + dz, LANTERN_ROOM) == z + dz) {
                    places.add(new int[]{x + dx, z + dz});
                }
            }
        }
        places.sort(Comparator.comparingInt(p -> (p[0] - x) * (p[0] - x) + (p[1] - z) * (p[1] - z))); // equals keep their order
        for (int[] p : places) {
            int ground = oracle.column(p[0], p[1]).surfaceY();
            if (ground >= hole && level(p[0], p[1])) {
                return new int[]{p[0], p[1], ground};
            }
        }
        return null;
    }

    private boolean level(int x, int z) {
        Column here = oracle.column(x, z);
        if (here.waterDepth() > Marker.WADE) {
            return false;
        }
        for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
            if (Math.abs(oracle.column(x + d[0], z + d[1]).surfaceY() - here.surfaceY()) > 1) {
                return false;
            }
        }
        return true;
    }

    /** Between lanterns in this biome: less where trees block the view. */
    private int distance(String biome) {
        return biome.endsWith(":swamp") || biome.contains("sparse") ? settings.lanternDistance() : settings.lanternDistanceDense();
    }

    // ---- both ------------------------------------------------------------------------------------------------

    private Marker marker(int at, int x, int z, int ground, Type type, String biome) {
        Point a = points.get(Math.max(0, at - 1)), b = points.get(Math.min(points.size() - 1, at + 1));
        double dx = b.x() - a.x(), dz = b.z() - a.z();
        boolean alongX = Math.abs(dx) >= Math.abs(dz);
        return new Marker(x, z, ground, type, biome, alongX ? dx < 0 ? -1 : 1 : 0, alongX ? 0 : dz < 0 ? -1 : 1);
    }

    /** Moves a block position away from the border of its chunk. */
    private static int room(int block, int margin) {
        int inChunk = Math.floorMod(block, 16);
        return block - inChunk + Math.clamp(inChunk, margin, 15 - margin);
    }

    private String biome(Point p) {
        return oracle.biome((int) Math.floor(p.x()), p.ground(), (int) Math.floor(p.z()));
    }
}
