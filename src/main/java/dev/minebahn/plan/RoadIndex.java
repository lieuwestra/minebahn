package dev.minebahn.plan;

import dev.minebahn.plan.Road.Point;
import dev.minebahn.terrain.TerrainOracle.Box;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;

/** Finds the pieces of road at a chunk. Works per small square of chunks and plans the surroundings ahead. */
public final class RoadIndex {

    /** Road pieces up to this many blocks outside a chunk are included. */
    public static final int MARGIN = 16;

    /** Small, so that a chunk only waits for roads that can really touch it. */
    private static final int REGION = 4;

    /** This many regions in every direction are planned ahead: 256 blocks. */
    private static final int AHEAD = 4;

    /** The part of a road between two neighbouring points. */
    public record Piece(Road road, int to) {
        public Point a() { return road.points().get(to - 1); }
        public Point b() { return road.points().get(to); }
        /** Height in half blocks, {@code t} from 0 at a to 1 at b. */
        public int height(double t) { return road.heights().at(to, t); }

        /** Whether the road is almost level here, so it may be a plank deck. */
        public boolean gentle(double t) { return road.heights().gentle(to, t); }
    }

    /** Everything needed to build one chunk: road pieces, markers, and village buildings and streets that must stay as they are. */
    public record Work(List<Piece> pieces, List<Marker> markers, List<Box> keep) {
        static final Work NONE = new Work(List.of(), List.of(), List.of());

        Work() {
            this(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        }

        public boolean isEmpty() { return pieces.isEmpty() && markers.isEmpty(); }

        public boolean mustKeep(int x, int z) {
            for (Box box : keep) {
                if (x >= box.minX() && x <= box.maxX() && z >= box.minZ() && z <= box.maxZ()) {
                    return true;
                }
            }
            return false;
        }
    }

    private record Key(int x, int z) {}

    private final NetworkPlanner planner;
    private final Executor background;
    private final BiConsumer<String, Throwable> onFailure;
    private final Memo<Key, Map<Key, Work>> regions = new Memo<>(this::plan);
    private final Set<Key> asked = ConcurrentHashMap.newKeySet();
    private final Set<Key> planned = ConcurrentHashMap.newKeySet();

    public RoadIndex(NetworkPlanner planner, Executor background, BiConsumer<String, Throwable> onFailure) {
        this.planner = planner;
        this.background = background;
        this.onFailure = onFailure;
    }

    /** Waits for the plan if it is not ready yet. */
    public Work at(int chunkX, int chunkZ) {
        Key region = new Key(Math.floorDiv(chunkX, REGION), Math.floorDiv(chunkZ, REGION));
        Map<Key, Work> work = regions.get(region);
        if (asked.add(region)) {
            for (int ring = 1; ring <= AHEAD; ring++) {
                for (int dx = -ring; dx <= ring; dx++) {
                    for (int dz = -ring; dz <= ring; dz++) {
                        Key next = new Key(region.x + dx, region.z + dz);
                        if (Math.max(Math.abs(dx), Math.abs(dz)) == ring && planned.add(next)) {
                            background.execute(() -> regions.get(next));
                        }
                    }
                }
            }
        }
        return work.getOrDefault(new Key(chunkX, chunkZ), Work.NONE);
    }

    private Map<Key, Work> plan(Key region) {
        Map<Key, Work> out = new HashMap<>();
        try {
            for (Road road : planner.roadsNear(region.x * REGION * 16, region.z * REGION * 16, REGION * 16, MARGIN)) {
                List<Box> village = planner.villagePieces(road);
                for (int i = 1; i < road.points().size(); i++) {
                    Point p = road.points().get(i);
                    Piece piece = new Piece(road, i);
                    Set<Key> chunks = new HashSet<>();
                    for (int dx = -MARGIN; dx <= MARGIN; dx += MARGIN) {
                        for (int dz = -MARGIN; dz <= MARGIN; dz += MARGIN) {
                            chunks.add(new Key(Math.floorDiv((int) Math.floor(p.x()) + dx, 16), Math.floorDiv((int) Math.floor(p.z()) + dz, 16)));
                        }
                    }
                    for (Key chunk : chunks) {
                        if (Math.floorDiv(chunk.x, REGION) == region.x && Math.floorDiv(chunk.z, REGION) == region.z) {
                            Work work = out.computeIfAbsent(chunk, k -> new Work());
                            if (work.pieces().isEmpty() || work.pieces().getLast().road() != road) {
                                village.stream().filter(b -> b.maxX() >= chunk.x * 16 - MARGIN && b.minX() < chunk.x * 16 + 16 + MARGIN
                                    && b.maxZ() >= chunk.z * 16 - MARGIN && b.minZ() < chunk.z * 16 + 16 + MARGIN).forEach(work.keep()::add);
                            }
                            work.pieces().add(piece);
                        }
                    }
                }
                for (Marker marker : road.markers()) {
                    Key chunk = new Key(Math.floorDiv(marker.x(), 16), Math.floorDiv(marker.z(), 16));
                    if (Math.floorDiv(chunk.x, REGION) == region.x && Math.floorDiv(chunk.z, REGION) == region.z) {
                        out.computeIfAbsent(chunk, k -> new Work()).markers().add(marker);
                    }
                }
            }
            // The order in which roads are found depends on where the search began.
            out.values().forEach(work -> work.markers().sort(Comparator.comparingInt(Marker::x).thenComparingInt(Marker::z)));
        } catch (RuntimeException | StackOverflowError e) {
            onFailure.accept("No roads in the area of " + region.x * REGION * 16 + " " + region.z * REGION * 16 + ": planning failed", e);
            return Map.of();
        }
        return out;
    }
}
