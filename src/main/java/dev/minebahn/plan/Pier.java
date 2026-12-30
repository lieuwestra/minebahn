package dev.minebahn.plan;

import dev.minebahn.terrain.TerrainOracle;
import dev.minebahn.terrain.TerrainOracle.Column;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The shape of a dock (decision D21): a small pier, always at right angles to the world grid.
 *
 * @param water height of the top water block; the deck lies half a block above it
 * @param biome biome of the land behind the shore, which decides the kind of wood
 */
public record Pier(int water, String biome, List<Cell> cells) {

    public enum Part {
        DECK,
        /** Deck on a post that stands on the bottom. */
        POST,
        /** A post that sticks out above the deck, to moor at. */
        BOLLARD
    }

    public record Cell(int x, int z, Part part) {}

    private enum Shape { STRAIGHT, WIDE_END, SIDE_ARM }

    /** Longest distance from the last point of the road to the end of a pier. */
    static final int MAX_LENGTH = 11;
    /** Water this deep at the end is enough. */
    private static final int DEEP = 2;
    /** Open water needed in front of the end, for a boat. */
    private static final int LAUNCH = 4;
    /** At least this many blocks of a pier are over water. */
    private static final int MIN_OVER_WATER = 3;
    private static final int POST_DISTANCE = 3;

    /** The deck height in half blocks, like the heights of a road. */
    public int height() {
        return 2 * water + 1;
    }

    /**
     * @param x    last point of the road on land
     * @param dirX direction of the water from there
     * @return the pier, or null if there is no place for one
     */
    static Pier plan(TerrainOracle oracle, Settings settings, double x, double z, double dirX, double dirZ, int water, String biome) {
        int fromX = (int) Math.floor(x), fromZ = (int) Math.floor(z);
        int[] alongX = {dirX < 0 ? -1 : 1, 0}, alongZ = {0, dirZ < 0 ? -1 : 1};
        boolean xFirst = Math.abs(dirX) >= Math.abs(dirZ);
        int[] first = xFirst ? alongX : alongZ, second = xFirst ? alongZ : alongX;
        for (int depth = DEEP; depth > 0; depth--) {
            int a = length(oracle, fromX, fromZ, first, water, depth), b = length(oracle, fromX, fromZ, second, water, depth);
            // Prefer the direction of the road, unless turning gives a clearly shorter pier.
            if (a > 0 && (b < 0 || a <= b + 3)) {
                return build(oracle, settings, fromX, fromZ, first, a, water, biome);
            }
            if (b > 0) {
                return build(oracle, settings, fromX, fromZ, second, b, water, biome);
            }
        }
        return null;
    }

    /** The shortest pier in this direction that ends in open water, or -1. */
    private static int length(TerrainOracle oracle, int x, int z, int[] dir, int water, int depth) {
        int shore = 0;
        while (shore <= MAX_LENGTH && !wet(oracle, x + dir[0] * shore, z + dir[1] * shore, water, 1)) {
            shore++;
        }
        for (int end = shore + MIN_OVER_WATER - 1; end <= MAX_LENGTH; end++) {
            boolean open = true;
            for (int k = shore; k <= end + LAUNCH && open; k++) {
                open = wet(oracle, x + dir[0] * k, z + dir[1] * k, water, k < end ? 1 : depth);
            }
            for (int side = -1; side <= 1 && open; side += 2) {
                open = wet(oracle, x + dir[0] * end + dir[1] * side, z + dir[1] * end + dir[0] * side, water, depth);
            }
            if (open) {
                return end;
            }
        }
        return -1;
    }

    private static boolean wet(TerrainOracle oracle, int x, int z, int water, int depth) {
        Column column = oracle.column(x, z);
        return column.water() && column.surfaceY() == water && column.waterDepth() >= depth;
    }

    private static Pier build(TerrainOracle oracle, Settings settings, int x, int z, int[] dir, int end, int water, String biome) {
        // Any fixed way of turning a place into a choice will do.
        int choice = Math.floorMod((x * 31 + z) * 0x9E3779B9 >>> 13, 6);
        Shape shape = Shape.values()[choice % 3];
        int arm = choice < 3 ? 1 : -1;
        Map<Long, Cell> cells = new LinkedHashMap<>();
        for (int k = 0; k <= end; k++) {
            for (int side = -1; side <= 1; side++) {
                boolean post = side != 0 && (end - k) % POST_DISTANCE == 0;
                put(cells, x, z, dir, k, side, k == end && side != 0 ? Part.BOLLARD : post ? Part.POST : Part.DECK);
            }
        }
        if (shape != Shape.STRAIGHT && end >= 4) {
            int left = shape == Shape.WIDE_END || arm < 0 ? shape == Shape.WIDE_END ? -2 : -3 : -1;
            int right = shape == Shape.WIDE_END || arm > 0 ? shape == Shape.WIDE_END ? 2 : 3 : 1;
            boolean open = true;
            for (int side = left; side <= right; side++) {
                open &= wet(oracle, x + dir[0] * end + dir[1] * side, z + dir[1] * end + dir[0] * side, water, 1)
                    && wet(oracle, x + dir[0] * (end - 1) + dir[1] * side, z + dir[1] * (end - 1) + dir[0] * side, water, 1);
            }
            for (int side = left; side <= right && open; side++) {
                boolean corner = side == left || side == right;
                put(cells, x, z, dir, end, side, corner ? Part.BOLLARD : Part.DECK);
                put(cells, x, z, dir, end - 1, side, corner && Math.abs(side) > 1 ? Part.POST : Part.DECK);
            }
        }
        for (Cell cell : cells.values()) {
            if (settings.excludedBiomes().contains(oracle.biome(cell.x, water, cell.z))) {
                return null;
            }
        }
        return new Pier(water, biome, List.copyOf(new ArrayList<>(cells.values())));
    }

    private static void put(Map<Long, Cell> cells, int x, int z, int[] dir, int along, int side, Part part) {
        int cx = x + dir[0] * along + dir[1] * side, cz = z + dir[1] * along + dir[0] * side;
        cells.put((long) cx << 32 | cz & 0xffffffffL, new Cell(cx, cz, part));
    }
}
