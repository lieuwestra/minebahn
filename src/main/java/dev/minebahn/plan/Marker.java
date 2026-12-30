package dev.minebahn.plan;

import dev.minebahn.plan.Road.Kind;
import dev.minebahn.plan.Road.Point;
import dev.minebahn.plan.Road.Section;
import dev.minebahn.terrain.TerrainOracle;
import dev.minebahn.terrain.TerrainOracle.Column;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;

/**
 * Shows the way where no road is built (decision D22).
 *
 * @param x      exact place. It comes from the plan alone: even the trees inside one chunk depend on the order in which chunks generate
 * @param ground predicted height of the land or water there
 * @param biome  decides the material
 * @param dirX   direction of the route, along one axis
 */
public record Marker(int x, int z, int ground, Type type, String biome, int dirX, int dirZ) {

    public enum Type {
        /** Tall, with a signal fire: for open water and ice. */
        BEACON,
        /** A post with a hanging lantern: for swamps, and biomes without a design of their own. */
        POST,
        /** Weathered stone with a lantern on top: for jungles. */
        PILLAR
    }

    /** A beacon stays this far away from the border of its chunk, so that one chunk can build all of it. */
    private static final int BEACON_ROOM = 1;
    /** Room for a lantern and the plants cleared around it. */
    private static final int LANTERN_ROOM = 2;
    /** A lantern may stand this far beside the route to find level ground. */
    private static final int ASIDE = 6;
    /** If that is not enough, it may move this many points along the route. */
    private static final int ALONG = 2;
    /** Ground this much lower than usual within {@link #AROUND} points is a hole, such as a cave opening. */
    private static final int HOLE = 8;
    private static final int AROUND = 12;
    /** Posts and pillars stand on the bottom of water up to this deep. */
    public static final int WADE = 5;
    /** Closer together than this, more beacons do not help to look around a corner. */
    private static final int MIN_BEACON_DISTANCE = 64;
    /** Land at least this far above the water hides a beacon. */
    private static final int HIDES = 4;
    /** Distance between the places looked at between two beacons. */
    private static final int LOOK = 16;

    /** All markers along a route. */
    static List<Marker> along(List<Point> points, List<Section> sections, TerrainOracle oracle, Settings settings) {
        List<Marker> out = new ArrayList<>();
        for (int i = 0; i < sections.size(); i++) {
            Section s = sections.get(i);
            switch (s.kind()) {
                case FERRY, ICE -> beacons(points, s, oracle, settings, out);
                case GAP -> {
                    // There is no dock at a landing in a jungle or swamp, so a marker stands at the shore instead.
                    boolean before = i > 0 && isWater(sections.get(i - 1)), after = i < sections.size() - 1 && isWater(sections.get(i + 1));
                    lanterns(points, s, before, after, oracle, settings, out);
                }
                default -> { }
            }
        }
        return out;
    }

    private static boolean isWater(Section s) {
        return s.kind() == Kind.FERRY || s.kind() == Kind.ICE;
    }

    /** As few beacons as possible, evenly spread, such that each can be seen from the one before it where possible. */
    private static void beacons(List<Point> points, Section s, TerrainOracle oracle, Settings settings, List<Marker> out) {
        int from = Math.max(0, s.from() - 1), to = Math.min(points.size() - 1, s.to() + 1);
        // Icebergs, which are not part of the predicted land, block the view.
        boolean icebergs = IntStream.rangeClosed(s.from(), s.to()).filter(i -> biome(oracle, points.get(i)).contains("frozen_ocean")).count() * 4 > s.to() - s.from() + 1;
        double length = (to - from) * Shaper.SPACING, middle = settings.beaconDistance() / (icebergs ? 2.0 : 1) - 2 * BEACON_ROOM, end = middle * 2 / 3;
        if (length <= end) {
            return; // the other side is in sight
        }
        int fewest = Math.max(1, (int) Math.ceil((length - 2 * end) / middle) + 1), water = points.get(s.from()).ground();
        List<Integer> places = spread(from, to, fewest);
        // More beacons only where that helps: around a headland it does, on a route right past an island it may not.
        for (int count = fewest + 1, hidden = hidden(points, places, water, oracle); hidden > 0 && length / count >= MIN_BEACON_DISTANCE; count++) {
            List<Integer> more = spread(from, to, count);
            int left = hidden(points, more, water, oracle);
            if (left < hidden) {
                hidden = left;
                places = more;
            }
        }
        for (int at : places.subList(1, places.size() - 1)) {
            Point p = points.get(at);
            out.add(marker(points, at, room((int) Math.floor(p.x()), BEACON_ROOM), room((int) Math.floor(p.z()), BEACON_ROOM), p.ground(), Type.BEACON, biome(oracle, p)));
        }
    }

    /** Both ends with beacons in between. The distance to an end is two thirds of that between beacons: a dock is harder to see. */
    private static List<Integer> spread(int from, int to, int count) {
        List<Integer> places = new ArrayList<>(List.of(from));
        double part = (to - from) / (3.0 * (count - 1) + 4);
        for (int k = 0; k < count; k++) {
            places.add(from + (int) Math.round(part * (2 + 3 * k)));
        }
        places.add(to);
        return places;
    }

    /** How often land stands between two neighbouring places. */
    private static int hidden(List<Point> points, List<Integer> places, int water, TerrainOracle oracle) {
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

    /** Lanterns through a jungle or swamp; closer together where trees block the view. */
    private static void lanterns(List<Point> points, Section s, boolean startsAtWater, boolean endsAtWater, TerrainOracle oracle, Settings settings, List<Marker> out) {
        int n = s.to() - s.from() + 1;
        String[] biomes = new String[n];
        double[] parts = new double[n + 1]; // how many distances between markers lie before each point
        String excluded = null;
        for (int i = 0; i < n; i++) {
            String here = biome(oracle, points.get(s.from() + i));
            // A stream or a clearing in the middle of a jungle gets the same markers as the jungle.
            excluded = settings.excludedBiomes().contains(here) || excluded == null ? here : excluded;
            biomes[i] = excluded;
            parts[i + 1] = parts[i] + Shaper.SPACING / (dense(excluded) ? settings.lanternDistanceDense() : settings.lanternDistance());
        }
        if (startsAtWater) {
            add(out, lantern(points, s, s.from(), biomes[0], oracle));
        }
        int count = (int) Math.ceil(parts[n]);
        for (int k = 1, i = 0; k < count; k++) {
            while (parts[i + 1] < parts[n] * k / count) {
                i++;
            }
            add(out, lantern(points, s, s.from() + i, biomes[i], oracle));
        }
        if (endsAtWater && n > 1) {
            add(out, lantern(points, s, s.to(), biomes[n - 1], oracle));
        }
    }

    private static void add(List<Marker> out, Marker marker) {
        if (marker != null) {
            out.add(marker);
        }
    }

    /**
     * The marker stands on the place closest to the route that is level and not in deep water or a hole.
     * Null if there is only a hole: nobody would see it there.
     */
    private static Marker lantern(List<Point> points, Section s, int wish, String biome, TerrainOracle oracle) {
        int[] near = IntStream.rangeClosed(Math.max(s.from(), wish - AROUND), Math.min(s.to(), wish + AROUND)).map(i -> points.get(i).ground()).sorted().toArray();
        int hole = near[near.length / 2] - HOLE;
        Type type = biome.contains("jungle") ? Type.PILLAR : Type.POST;
        for (int k = 0; k <= 2 * ALONG; k++) {
            int at = wish + (k % 2 == 0 ? -k / 2 : (k + 1) / 2);
            if (at < s.from() || at > s.to()) {
                continue;
            }
            int[] best = place(points.get(at), hole, oracle);
            if (best != null) {
                return marker(points, at, best[0], best[1], best[2], type, biome);
            }
        }
        int x = room((int) Math.floor(points.get(wish).x()), LANTERN_ROOM), z = room((int) Math.floor(points.get(wish).z()), LANTERN_ROOM);
        int ground = oracle.column(x, z).surfaceY();
        return ground < hole ? null : marker(points, wish, x, z, ground, type, biome);
    }

    /** Level ground beside one point of the route, with its height; or null. */
    private static int[] place(Point point, int hole, TerrainOracle oracle) {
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
            if (ground >= hole && level(oracle, p[0], p[1])) {
                return new int[]{p[0], p[1], ground};
            }
        }
        return null;
    }

    private static boolean level(TerrainOracle oracle, int x, int z) {
        Column here = oracle.column(x, z);
        if (here.waterDepth() > WADE) {
            return false;
        }
        for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
            if (Math.abs(oracle.column(x + d[0], z + d[1]).surfaceY() - here.surfaceY()) > 1) {
                return false;
            }
        }
        return true;
    }

    private static Marker marker(List<Point> points, int at, int x, int z, int ground, Type type, String biome) {
        Point a = points.get(Math.max(0, at - 1)), b = points.get(Math.min(points.size() - 1, at + 1));
        double dx = b.x() - a.x(), dz = b.z() - a.z();
        boolean alongX = Math.abs(dx) >= Math.abs(dz);
        return new Marker(x, z, ground, type, biome, alongX ? dx < 0 ? -1 : 1 : 0, alongX ? 0 : dz < 0 ? -1 : 1);
    }

    private static boolean dense(String biome) {
        return !biome.endsWith(":swamp") && !biome.contains("sparse");
    }

    /** Moves a block position away from the border of its chunk. */
    private static int room(int block, int margin) {
        int inChunk = Math.floorMod(block, 16);
        return block - inChunk + Math.clamp(inChunk, margin, 15 - margin);
    }

    private static String biome(TerrainOracle oracle, Point p) {
        return oracle.biome((int) Math.floor(p.x()), p.ground(), (int) Math.floor(p.z()));
    }
}
