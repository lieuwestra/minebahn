package dev.minebahn.plan;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;

/**
 * The exact heights of a road in half blocks, one for about every block along the line. Two neighbouring heights
 * differ by half a block at most (a slab), or by one block between two whole heights (stairs). Every chunk reads the
 * same numbers, so a road always fits together at chunk borders.
 */
public final class Heights {

    /** How far the search may look away from the wished height, in half blocks. */
    private static final int SEARCH = 4;
    /** Price of going up or down half a block. Makes the road ignore small bumps. */
    private static final double CHANGE = 4;
    /** Extra price of stairs, so slabs are used where they are enough. */
    private static final double STAIRS = 6;
    /** Extra price of staying on slabs, so flat stretches use whole blocks. */
    private static final double HALF = 0.8;
    /** How strongly a fixed height is respected. */
    private static final double FIXED = 1000;
    /** On stretches shorter than this the height stays the same, as one block could skip over the stretch. */
    private static final double SHORT = 0.75;

    /** The slope for a deck is measured this many blocks to both sides. */
    private static final int DECK = 6;

    private final short[] half;
    /** For every piece of road, where its heights begin. */
    private final int[] start;

    private Heights(short[] half, int[] start) {
        this.half = half;
        this.start = start;
    }

    private static int count(double length) {
        return Math.max(1, (int) Math.rint(length));
    }

    /**
     * Finds the steps that follow the wished heights best.
     *
     * @param wish   wished height at every point
     * @param fixed  points whose height should be met exactly
     * @param length distance between a point and the one before it
     */
    static Heights fit(double[] wish, boolean[] fixed, double[] length) {
        int[] start = new int[Math.max(1, wish.length)];
        for (int i = 1; i < wish.length; i++) {
            start[i] = start[i - 1] + count(length[i]);
        }
        int n = start[start.length - 1], width = 2 * SEARCH + 1;
        int[] base = new int[n];
        byte[][] from = new byte[n][width];
        double[] cost = new double[width];
        int at = 0;
        for (int i = 1; i < wish.length; i++) {
            int steps = count(length[i]);
            for (int k = 0; k < steps; k++, at++) {
                double target = 2 * (wish[i - 1] + (wish[i] - wish[i - 1]) * (k + 0.5) / steps);
                double weight = 1;
                if (k == 0 && fixed[i - 1]) {
                    target = 2 * wish[i - 1];
                    weight = FIXED;
                } else if (k == steps - 1 && fixed[i]) {
                    target = 2 * wish[i];
                    weight = FIXED;
                }
                base[at] = (int) Math.rint(target) - SEARCH;
                double[] next = new double[width];
                for (int s = 0; s < width; s++) {
                    int height = base[at] + s;
                    double best = at == 0 ? 0 : Double.POSITIVE_INFINITY;
                    for (int change = -2; at > 0 && change <= 2; change++) {
                        int before = height - change - base[at - 1];
                        boolean stairs = change == 2 || change == -2;
                        if (before < 0 || before >= width || stairs && (height & 1) != 0 || change != 0 && length[i] / steps < SHORT) {
                            continue;
                        }
                        double total = cost[before] + CHANGE * Math.abs(change) + (stairs ? STAIRS : 0);
                        if (total < best) {
                            best = total;
                            from[at][s] = (byte) before;
                        }
                    }
                    next[s] = best + weight * (height - target) * (height - target) + ((height & 1) != 0 ? HALF : 0);
                }
                cost = next;
            }
        }
        int s = 0;
        for (int k = 1; k < width; k++) {
            if (cost[k] < cost[s]) {
                s = k;
            }
        }
        short[] half = new short[n];
        for (int i = n - 1; i >= 0; i--) {
            half[i] = (short) (base[i] + s);
            s = from[i][s];
        }
        return new Heights(half, start);
    }

    /**
     * @param to the point at the end of a piece of road
     * @param t  how far along the piece, from 0 to 1
     * @return the height in half blocks; 140 means the top block of the road is at y = 70
     */
    public int at(int to, double t) {
        int steps = start[to] - start[to - 1];
        return half[start[to - 1] + Math.clamp((int) Math.floor(t * steps), 0, steps - 1)];
    }

    /** Whether the road is gentle enough around this place for a plank deck: no stairs, and at most 1 block up in 4. */
    public boolean gentle(int to, double t) {
        int steps = start[to] - start[to - 1], at = start[to - 1] + Math.clamp((int) Math.floor(t * steps), 0, steps - 1);
        int from = Math.max(0, at - DECK), end = Math.min(half.length - 1, at + DECK);
        for (int i = from + 1; i <= end; i++) {
            if (Math.abs(half[i] - half[i - 1]) > 1) {
                return false;
            }
        }
        return Math.abs(half[end] - half[from]) <= DECK;
    }

    /** All heights in order, in half blocks. */
    List<Integer> all() {
        List<Integer> out = new java.util.ArrayList<>(half.length);
        for (short h : half) {
            out.add((int) h);
        }
        return out;
    }

    void write(DataOutputStream out) throws IOException {
        out.writeInt(start.length);
        for (int i : start) {
            out.writeInt(i);
        }
        for (short h : half) {
            out.writeShort(h);
        }
    }

    static Heights read(DataInputStream in) throws IOException {
        int points = in.readInt();
        if (points < 1 || points > in.available()) {
            throw new IOException("Impossible length " + points);
        }
        int[] start = new int[points];
        for (int i = 0; i < points; i++) {
            start[i] = in.readInt();
        }
        short[] half = new short[Math.clamp(start[points - 1], 0, in.available())];
        for (int i = 0; i < half.length; i++) {
            half[i] = in.readShort();
        }
        return new Heights(half, start);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Heights h && Arrays.equals(half, h.half) && Arrays.equals(start, h.start);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(half);
    }
}
