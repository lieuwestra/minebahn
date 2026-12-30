package dev.minebahn.plan;

import dev.minebahn.plan.Road.Dock;
import dev.minebahn.plan.Road.Kind;
import dev.minebahn.plan.Road.Point;
import dev.minebahn.plan.RouteSearch.Area;
import dev.minebahn.terrain.TerrainOracle;
import dev.minebahn.terrain.TerrainOracle.Column;
import dev.minebahn.terrain.TerrainOracle.Village;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Turns a coarse path into a smooth line with a height and a kind for every point. */
final class Shaper {

    /** Distance between points of the finished line, in blocks. */
    static final double SPACING = 4;

    /** Normal steepest slope: half a block (one slab) per block. */
    static final double MAX_SLOPE = 0.5;

    /** Steepest slope where the land is too rough for the normal one: a flight of stairs. */
    static final double STAIR_SLOPE = 1;

    /** Cuts and fills deeper than this make the road switch to stairs. */
    private static final double DEEP = 4;

    private static final int SMOOTHING_ROUNDS = 40;

    /** Share of a crossing that must have ice before players are expected to walk over it. */
    private static final double FROZEN = 0.9;

    /** A hole counts as a pit when it is at least this much deeper than the land within {@link #PIT_REACH} points. */
    private static final int PIT_DEPTH = 8;
    private static final int PIT_REACH = 5;

    /** Steepest slope of a deck over a hole. */
    private static final double DECK_SLOPE = 0.2;

    /** Peaks up to twice this many points wide are dug away, by at most {@link #PEAK_CUT} blocks. */
    private static final int PEAK_REACH = 5;
    private static final int PEAK_CUT = 4;
    /** Lower peaks than this are left alone: the road follows them gently. */
    private static final int PEAK = 3;

    /** Closer than this to a road it branches off from, a road has the same height as that road. */
    private static final double BESIDE = 5;

    /** The bed of a ford lies this many blocks below the water surface. */
    private static final int FORD_DEPTH = 1;

    /** The wood of a dock follows the land this many points behind the shore, so a beach does not decide it. */
    private static final int INLAND = 6;

    /** The land is reshaped up to this far from a village. */
    private static final int SHAPED = 24;

    private Shaper() {}

    /**
     * Rounds corners. A point only moves to a place inside {@code area}.
     *
     * @param first how many blocks at the start are a straight continuation of a street, and must stay so
     * @param last  the same for the end
     */
    static List<double[]> smooth(List<double[]> path, Area area, int first, int last) {
        List<double[]> line = resample(path);
        double[] free = new double[line.size()];
        for (int i = 0; i < free.length; i++) {
            free[i] = Math.min(freedom(i * SPACING, first), freedom((free.length - 1 - i) * SPACING, last));
        }
        for (int round = 0; round < SMOOTHING_ROUNDS; round++) {
            List<double[]> next = new ArrayList<>(line);
            for (int i = 1; i < line.size() - 1; i++) {
                double[] p = line.get(i - 1), q = line.get(i), r = line.get(i + 1);
                double x = q[0] + free[i] * (p[0] - 2 * q[0] + r[0]) / 4, z = q[1] + free[i] * (p[1] - 2 * q[1] + r[1]) / 4;
                if (free[i] > 0 && area.contains(x, z)) {
                    next.set(i, new double[]{x, z});
                }
            }
            line = next;
        }
        return resample(line);
    }

    /** How freely a point moves while corners are rounded: not at all on the straight part, and gradually more after it. */
    private static double freedom(double distance, int straight) {
        return straight == 0 ? 1 : Math.clamp((distance - straight + 8) / 24, 0, 1);
    }

    private static List<double[]> resample(List<double[]> path) {
        List<double[]> out = new ArrayList<>();
        out.add(path.getFirst());
        double left = SPACING;
        for (int i = 1; i < path.size(); i++) {
            double[] a = path.get(i - 1), b = path.get(i);
            double dx = b[0] - a[0], dz = b[1] - a[1], length = Math.sqrt(dx * dx + dz * dz), at = 0;
            while (length - at >= left) {
                at += left;
                out.add(new double[]{a[0] + dx * at / length, a[1] + dz * at / length});
                left = SPACING;
            }
            left -= length - at;
        }
        if (left < SPACING * 0.75) {
            out.add(path.getLast());
        } else if (out.size() > 1) {
            out.set(out.size() - 1, path.getLast());
        }
        return out;
    }

    record Line(List<Point> points, Heights heights) {}

    /**
     * @param villages the villages this road serves; the game reshapes the land around their houses
     * @param joined roads this one branches off from; close to them it stays at their height
     * @param dock   height of the water if the line ends at a dock, otherwise null
     * @return the finished line, or null if it contains a ferry crossing that is too long
     */
    static Line build(List<double[]> line, TerrainOracle oracle, Settings settings, List<Road> joined, List<Village> villages, Integer dock) {
        int n = line.size();
        int[] ground = new int[n];
        boolean[] water = new boolean[n], ice = new boolean[n], excluded = new boolean[n];
        double[] length = new double[n];
        for (int i = 0; i < n; i++) {
            int x = (int) Math.floor(line.get(i)[0]), z = (int) Math.floor(line.get(i)[1]);
            Column column = villages.stream().filter(v -> v.bounds().near(x, z, SHAPED)).findFirst()
                .map(v -> oracle.column(x, z, v)).orElseGet(() -> oracle.column(x, z));
            ground[i] = column.surfaceY();
            water[i] = column.water();
            ice[i] = water[i] && oracle.freezes(x, column.surfaceY(), z);
            excluded[i] = settings.excludedBiomes().contains(oracle.biome(x, column.surfaceY(), z));
            if (i > 0) {
                double dx = line.get(i)[0] - line.get(i - 1)[0], dz = line.get(i)[1] - line.get(i - 1)[1];
                length[i] = Math.sqrt(dx * dx + dz * dz);
            }
        }
        Kind[] kinds = kinds(water, ice, excluded, settings);
        if (kinds == null) {
            return null;
        }
        int[] bridged = bridgePits(ground), land = cutPeaks(bridged);
        boolean[] pit = new boolean[n];
        for (int i = 0; i < n; i++) {
            pit[i] = bridged[i] != ground[i];
        }
        double[] wish = new double[n];
        boolean[] fixed = water.clone();
        for (int i = 0; i < n; i++) {
            wish[i] = water[i] ? ground[i] : land[i];
            for (Road road : joined) {
                Integer height = road.heightNear(line.get(i)[0], line.get(i)[1], BESIDE);
                if (height != null) {
                    wish[i] = height / 2.0;
                    fixed[i] = true;
                }
            }
        }
        for (int i = 0; i < n; i++) {
            if (kinds[i] == Kind.FORD) {
                wish[i] = ground[i] - FORD_DEPTH;
            }
            // The road arrives at a dock at the height of its deck.
            Integer level = kinds[i] != Kind.ROAD ? null : i > 0 && kinds[i - 1] == Kind.FERRY ? Integer.valueOf(ground[i - 1])
                : i < n - 1 && kinds[i + 1] == Kind.FERRY ? Integer.valueOf(ground[i + 1]) : i == n - 1 ? dock : null;
            if (level != null) {
                wish[i] = level + 0.5;
                fixed[i] = true;
            }
        }
        // Meet the village street, or the place where another road was joined, exactly.
        fixed[0] = fixed[n - 1] = true;
        Heights heights = Heights.fit(heights(wish, fixed, pit, length), fixed, length);
        List<Point> points = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            double y = n == 1 ? wish[0] : (i == 0 ? heights.at(1, 0) : heights.at(i, 1)) / 2.0;
            points.add(new Point(line.get(i)[0], line.get(i)[1], ground[i], y, kinds[i]));
        }
        return new Line(points, heights);
    }

    static Kind[] kinds(boolean[] water, boolean[] ice, boolean[] excluded, Settings settings) {
        int n = water.length;
        Kind[] kinds = new Kind[n];
        for (int from = 0, to; from < n; from = to) {
            to = from;
            while (to < n && water[to] == water[from]) {
                to++;
            }
            double width = (to - from) * SPACING;
            int frozen = 0;
            for (int i = from; i < to; i++) {
                frozen += ice[i] ? 1 : 0;
            }
            if (water[from] && frozen >= FROZEN * (to - from)) {
                Arrays.fill(kinds, from, to, Kind.ICE);
                continue;
            }
            if (water[from] && width > Math.max(settings.maxFerryLength(), settings.maxFordWidth())) {
                return null;
            }
            Arrays.fill(kinds, from, to, !water[from] ? Kind.ROAD : width <= settings.maxFordWidth() ? Kind.FORD : Kind.FERRY);
        }
        // A scrap of land between two ferries is passed by instead of getting two docks.
        absorb(kinds, Kind.FERRY, settings);
        for (int i = 0; i < n; i++) {
            if (excluded[i]) {
                kinds[i] = Kind.GAP;
            }
        }
        absorb(kinds, Kind.GAP, settings);
        return kinds;
    }

    /** Pieces that are too short and have the given kind on both sides become that kind too. */
    private static void absorb(Kind[] kinds, Kind around, Settings settings) {
        for (int from = 0, to; from < kinds.length; from = to) {
            to = from;
            while (to < kinds.length && (kinds[to] == around) == (kinds[from] == around)) {
                to++;
            }
            if (kinds[from] != around && from > 0 && to < kinds.length && (to - from) * SPACING < settings.minPiece()) {
                Arrays.fill(kinds, from, to, around);
            }
        }
    }

    /** Replaces narrow holes, such as cave openings, by the land around them, so the road passes over. */
    static int[] bridgePits(int[] ground) {
        int[] out = ground.clone();
        for (int i = 0; i < ground.length; i++) {
            int[] near = Arrays.copyOfRange(ground, Math.max(0, i - PIT_REACH), Math.min(ground.length, i + PIT_REACH + 1));
            Arrays.sort(near);
            int usual = near[near.length / 2];
            if (ground[i] < usual - PIT_DEPTH) {
                out[i] = usual;
            }
        }
        return out;
    }

    /** Lowers narrow peaks, so the road goes through and not up and straight down again. Steady climbs stay as they are. */
    static int[] cutPeaks(int[] ground) {
        int n = ground.length, more = 2 * PEAK_REACH;
        // The land is taken to go on level at both ends, so a road that ends high, such as at a village, is not seen as a peak.
        int[] land = new int[n + 2 * more], lowest = land.clone(), out = new int[n];
        for (int i = 0; i < land.length; i++) {
            land[i] = ground[Math.clamp(i - more, 0, n - 1)];
        }
        for (int i = PEAK_REACH; i < land.length - PEAK_REACH; i++) {
            lowest[i] = Arrays.stream(land, i - PEAK_REACH, i + PEAK_REACH + 1).min().getAsInt();
        }
        for (int i = 0; i < n; i++) {
            out[i] = Arrays.stream(lowest, i + more - PEAK_REACH, i + more + PEAK_REACH + 1).max().getAsInt();
        }
        for (int from = 0, to; from < n; from = to) {
            int height = 0;
            for (to = from; to < n && out[to] < ground[to]; to++) {
                height = Math.max(height, ground[to] - out[to]);
            }
            for (int i = from; i < to; i++) {
                out[i] = height < PEAK ? ground[i] : Math.max(out[i], ground[i] - PEAK_CUT);
            }
            to = Math.max(to, from + 1);
        }
        return out;
    }

    /**
     * Wished heights: gentle where possible, stairs around places that would need a deep cut or fill.
     *
     * @param fixed  points that must keep their height, such as water
     * @param pit    points over a hole, where the road becomes a deck and stays almost level
     * @param length distance between a point and the one before it
     */
    static double[] heights(double[] ground, boolean[] fixed, boolean[] pit, double[] length) {
        int n = ground.length;
        double[] slope = new double[n];
        for (int i = 0; i < n; i++) {
            // Beside another road, its slope is followed.
            slope[i] = i > 0 && fixed[i] && fixed[i - 1] ? STAIR_SLOPE : MAX_SLOPE;
        }
        level(slope, pit);
        double[] y = follow(ground, fixed, length, slope);
        for (int i = 0; i < n; i++) {
            double off = Math.abs(y[i] - ground[i]);
            if (off > DEEP) {
                int around = (int) (off / (MAX_SLOPE * SPACING)) + 1;
                Arrays.fill(slope, Math.max(0, i - around), Math.min(n, i + around + 1), STAIR_SLOPE);
            }
        }
        level(slope, pit);
        return follow(ground, fixed, length, slope);
    }

    private static void level(double[] slope, boolean[] pit) {
        for (int i = 0; i < pit.length; i++) {
            if (pit[i]) {
                Arrays.fill(slope, i, Math.min(pit.length, i + 2), DECK_SLOPE);
            }
        }
    }

    /** Halfway between the lowest and highest line that respect the maximum slope, except at fixed points. */
    private static double[] follow(double[] ground, boolean[] fixed, double[] length, double[] slope) {
        int n = ground.length;
        double[] high = new double[n], low = new double[n], min = new double[n], max = new double[n];
        for (int i = 0; i < n; i++) {
            high[i] = low[i] = ground[i];
            min[i] = fixed[i] ? ground[i] : Double.NEGATIVE_INFINITY;
            max[i] = fixed[i] ? ground[i] : Double.POSITIVE_INFINITY;
        }
        for (int pass = 0; pass < 2; pass++) {
            for (int k = 1; k < n; k++) {
                int i = pass == 0 ? k : n - 1 - k, before = pass == 0 ? i - 1 : i + 1;
                double step = slope[Math.max(i, before)] * length[Math.max(i, before)];
                high[i] = Math.max(high[i], high[before] - step);
                low[i] = Math.min(low[i], low[before] + step);
                min[i] = Math.max(min[i], min[before] - step);
                max[i] = Math.min(max[i], max[before] + step);
            }
        }
        double[] y = new double[n];
        for (int i = 0; i < n; i++) {
            y[i] = Math.max(min[i], Math.min(max[i], (high[i] + low[i]) / 2));
        }
        return y;
    }

    /** One dock at each land end of every ferry crossing where there is a place for it. */
    static List<Dock> docks(List<Point> points, TerrainOracle oracle, Settings settings) {
        List<Dock> docks = new ArrayList<>();
        for (int i = 1; i < points.size(); i++) {
            Point a = points.get(i - 1), b = points.get(i);
            Dock dock = null;
            if (a.kind() == Kind.ROAD && b.kind() == Kind.FERRY) {
                dock = dock(points, i - 1, -1, b.x(), b.z(), b.ground(), oracle, settings);
            } else if (a.kind() == Kind.FERRY && b.kind() == Kind.ROAD) {
                dock = dock(points, i, 1, a.x(), a.z(), a.ground(), oracle, settings);
            }
            // Right at a village the street itself must be level with the deck.
            boolean street = i == 1 && a.kind() == Kind.ROAD || i == points.size() - 1 && b.kind() == Kind.ROAD;
            if (dock != null && (!street || Math.abs((a.kind() == Kind.ROAD ? a : b).ground() - dock.pier().water() - 0.5) < 1)) {
                docks.add(dock);
            }
        }
        return docks;
    }

    /**
     * @param at     the last point on land
     * @param inland which way along the line the land lies
     * @return the dock, or null if there is no place for one
     */
    static Dock dock(List<Point> points, int at, int inland, double waterX, double waterZ, int water, TerrainOracle oracle, Settings settings) {
        if (points.get(at).y() != water + 0.5) {
            return null; // a street or cliff is so close that the road cannot come down to the water
        }
        Point land = points.get(at), behind = points.get(Math.clamp(at + (long) inland * INLAND, 0, points.size() - 1));
        double dx = waterX - land.x(), dz = waterZ - land.z(), length = Math.sqrt(dx * dx + dz * dz);
        String biome = oracle.biome((int) Math.floor(behind.x()), behind.ground(), (int) Math.floor(behind.z()));
        Pier pier = Pier.plan(oracle, settings, land.x(), land.z(), dx / length, dz / length, water, biome);
        return pier == null ? null : new Dock(land.x(), land.z(), dx / length, dz / length, pier);
    }
}
