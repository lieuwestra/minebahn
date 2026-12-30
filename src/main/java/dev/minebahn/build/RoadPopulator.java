package dev.minebahn.build;

import dev.minebahn.plan.Marker;
import dev.minebahn.plan.Pier;
import dev.minebahn.plan.Road;
import dev.minebahn.plan.Road.Kind;
import dev.minebahn.plan.Road.Point;
import dev.minebahn.plan.RoadIndex;
import dev.minebahn.plan.RoadIndex.Piece;
import dev.minebahn.plan.RoadIndex.Work;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Snowable;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.generator.BlockPopulator;
import org.bukkit.generator.LimitedRegion;
import org.bukkit.generator.WorldInfo;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.BiConsumer;

/**
 * Places road blocks while a chunk generates. Called from several threads at once, so it keeps no state of its own.
 * The height of the road comes from the plan and never from the blocks that are found, so chunks always fit together.
 */
public final class RoadPopulator extends BlockPopulator {

    private static final double HALF_WIDTH = 1.5;
    /** The ragged edge: some blocks up to this far from the middle are road as well. */
    private static final double EDGE = 2.2;
    /** Land beside the road is sloped up or down to meet it, over at most this many blocks. */
    private static final int BANK = 6;
    private static final int HEADROOM = 4;
    /** Lower land than this is not filled up; planks go across. */
    private static final int MAX_FILL = 6;
    /** Steep road is never made of planks. It stands on stone down to land at most this much lower. */
    private static final int MAX_WALL = 24;
    /** Over anything deeper, steep road is only this many blocks thick. */
    private static final int ARCH = 2;
    /** Land up to this much higher is dug away to the sky; under anything higher only the headroom is cleared. */
    private static final int MAX_CUT = 12;
    /** Neighbouring chunks may grow leaves over a road that is already there; this strip around the chunk is cleaned up. */
    private static final int OVERHANG = 8;
    static final int NONE = Integer.MIN_VALUE;

    /** The ground beside a ford is raised up to this deep below its bed. */
    private static final int MAX_SHOAL = 16;

    private record Spot(int x, int z) {}

    private record Deck(Pier pier, Pier.Part part) {}

    /** @param height height of the road in half blocks, see {@link dev.minebahn.plan.Heights} */
    private record Hit(double distance, int height, boolean gentle, int water, double dirX, double dirZ) {
        /** Top full block, with a slab above it if {@link #half}. */
        int y() { return Math.floorDiv(height, 2); }
        boolean half() { return (height & 1) != 0; }
        boolean closerThan(Hit other) {
            return distance != other.distance ? distance < other.distance : height < other.height;
        }
    }

    /** The land in one column as it was before any road; {@code water} is the top of water or lava on it, or {@link #NONE}. */
    record Land(int y, BlockData top, int water) {}

    private final RoadIndex index;
    private final Set<String> excludedBiomes;
    private final Map<Palette.Group, Mix> surfaces;
    private final BiConsumer<String, Throwable> onFailure;

    /** @param surfaces the blocks of the road surface for every group of biomes */
    public RoadPopulator(RoadIndex index, Set<String> excludedBiomes, Map<Palette.Group, Mix> surfaces, BiConsumer<String, Throwable> onFailure) {
        this.index = index;
        this.excludedBiomes = excludedBiomes;
        this.surfaces = Map.copyOf(surfaces);
        this.onFailure = onFailure;
    }

    @Override
    public void populate(WorldInfo world, Random unused, int chunkX, int chunkZ, LimitedRegion region) {
        try {
            Work work = index.at(chunkX, chunkZ);
            if (!work.isEmpty()) {
                build(world, chunkX, chunkZ, region, work);
            }
        } catch (RuntimeException | LinkageError e) {
            // Without this, the server would stop: it cannot go on without the chunk.
            onFailure.accept("The road at " + chunkX * 16 + " " + chunkZ * 16 + " in " + world.getName() + " is incomplete", e);
        }
    }

    private void build(WorldInfo world, int chunkX, int chunkZ, LimitedRegion region, Work work) {
        int x0 = chunkX * 16, z0 = chunkZ * 16;
        Map<Spot, Hit> hits = new HashMap<>();
        for (Piece piece : work.pieces()) {
            if (built(piece.b()) && built(piece.a())) {
                cover(piece, x0 - OVERHANG, z0 - OVERHANG, 16 + 2 * OVERHANG, hits);
            }
        }
        hits.entrySet().removeIf(e -> work.mustKeep(e.getKey().x, e.getKey().z) || excluded(region, e.getKey().x, e.getValue().y(), e.getKey().z));
        Map<Spot, Deck> decks = new HashMap<>();
        Set<Road> roads = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<TreeCutter.Column> posts = new HashSet<>();
        for (Piece piece : work.pieces()) {
            if (roads.add(piece.road())) {
                piece.road().markers().forEach(m -> posts.add(new TreeCutter.Column(m.x(), m.z())));
                for (Road.Dock dock : piece.road().docks()) {
                    for (Pier.Cell cell : dock.pier().cells()) {
                        if (cell.x() >= x0 - OVERHANG && cell.x() < x0 + 16 + OVERHANG && cell.z() >= z0 - OVERHANG && cell.z() < z0 + 16 + OVERHANG
                            && !work.mustKeep(cell.x(), cell.z())) {
                            decks.put(new Spot(cell.x(), cell.z()), new Deck(dock.pier(), cell.part()));
                        }
                    }
                }
            }
        }
        new Chunk(world, region, hits, decks, posts, x0, z0).build();
        MarkerBuilder markers = new MarkerBuilder(world, region, x0, z0, (x, z) -> {
            Hit hit = hits.get(new Spot(x, z));
            return hit != null && hit.distance <= EDGE || decks.containsKey(new Spot(x, z)) || work.mustKeep(x, z);
        });
        for (Marker marker : work.markers()) {
            markers.build(marker);
        }
    }

    private static boolean built(Point p) {
        return Road.built(p.kind());
    }

    /** Finds the block columns on and beside this piece of road and remembers the closest place on the road for each. */
    private static void cover(Piece piece, int minX, int minZ, int size, Map<Spot, Hit> hits) {
        Point a = piece.a(), b = piece.b();
        double reach = HALF_WIDTH + BANK;
        int water = a.kind() == Kind.FORD ? a.ground() : b.kind() == Kind.FORD ? b.ground() : NONE;
        int fromX = Math.max(minX, (int) Math.floor(Math.min(a.x(), b.x()) - reach)), toX = Math.min(minX + size - 1, (int) Math.floor(Math.max(a.x(), b.x()) + reach));
        int fromZ = Math.max(minZ, (int) Math.floor(Math.min(a.z(), b.z()) - reach)), toZ = Math.min(minZ + size - 1, (int) Math.floor(Math.max(a.z(), b.z()) + reach));
        double dx = b.x() - a.x(), dz = b.z() - a.z(), length = dx * dx + dz * dz;
        for (int x = fromX; x <= toX; x++) {
            for (int z = fromZ; z <= toZ; z++) {
                double px = x + 0.5 - a.x(), pz = z + 0.5 - a.z();
                double t = length == 0 ? 0 : Math.clamp((px * dx + pz * dz) / length, 0, 1);
                double ox = px - t * dx, oz = pz - t * dz, distance = Math.sqrt(ox * ox + oz * oz);
                if (distance <= reach) {
                    hits.merge(new Spot(x, z), new Hit(distance, piece.height(t), piece.gentle(t), water, dx, dz), (p, q) -> q.closerThan(p) ? q : p);
                }
            }
        }
    }

    private boolean excluded(LimitedRegion region, int x, int y, int z) {
        return excludedBiomes.contains(region.getComputedBiome(x, y, z).getKey().toString());
    }

    /** The work on one chunk. */
    private final class Chunk {
        private final WorldInfo world;
        private final LimitedRegion region;
        private final Map<Spot, Hit> hits;
        private final Map<Spot, Deck> decks;
        private final int x0, z0;
        private final TreeCutter trees;
        private final Map<Spot, Land> before = new HashMap<>();

        Chunk(WorldInfo world, LimitedRegion region, Map<Spot, Hit> hits, Map<Spot, Deck> decks, Set<TreeCutter.Column> posts, int x0, int z0) {
            this.world = world;
            this.region = region;
            this.hits = hits;
            this.decks = decks;
            this.x0 = x0;
            this.z0 = z0;
            trees = new TreeCutter(world, region, excludedBiomes, posts);
        }

        void build() {
            // Look at everything first: digging and filling must not change what the next column sees.
            for (int x = x0; x < x0 + 16; x++) {
                for (int z = z0; z < z0 + 16; z++) {
                    before.put(new Spot(x, z), land(world, region, x, z));
                }
            }
            for (int x = x0; x < x0 + 16; x++) {
                for (int z = z0; z < z0 + 16; z++) {
                    Spot spot = new Spot(x, z);
                    Hit hit = hits.get(spot);
                    Deck deck = decks.get(spot);
                    Land land = before.get(spot);
                    if (deck != null) {
                        dock(spot, deck, land);
                    } else if (hit == null) {
                        continue;
                    } else if (hit.water != NONE && (hit.distance > HALF_WIDTH || hit.y() < hit.water)) {
                        ford(spot, hit, land);
                    } else if (hit.distance <= HALF_WIDTH) {
                        road(spot, hit, land);
                    } else if (raggedEdge(spot, hit) && !hit.half() && land.y == hit.y() && land.water == NONE && natural(land.top.getMaterial())) {
                        clear(spot, hit.y() + 1, hit.y() + HEADROOM);
                        region.setType(x, hit.y(), z, surface(spot, palette(spot, hit)));
                    } else {
                        bank(spot, hit, land);
                    }
                }
            }
            hits.forEach((spot, hit) -> {
                if (hit.distance <= HALF_WIDTH || raggedEdge(spot, hit)) {
                    clearOverhang(spot, Math.max(hit.y(), hit.water));
                }
            });
            decks.forEach((spot, deck) -> clearOverhang(spot, deck.pier.water() + 1));
            trees.uncovered().forEach(column -> snow(new Spot(column.x(), column.z())));
        }

        /** Lays the snow that a removed tree carried on the land below, but not on the road. */
        private void snow(Spot spot) {
            Hit hit = hits.get(spot);
            if (hit != null && (hit.distance <= HALF_WIDTH || raggedEdge(spot, hit)) || decks.containsKey(spot)) {
                return;
            }
            int y = region.getHighestBlockYAt(spot.x, spot.z);
            Material top = region.getType(spot.x, y, spot.z);
            if (y + 1 >= world.getMaxHeight() || !region.getType(spot.x, y + 1, spot.z).isAir() || !natural(top) && !Tag.LEAVES.isTagged(top)) {
                return;
            }
            region.setType(spot.x, y + 1, spot.z, Material.SNOW);
            if (region.getBlockData(spot.x, y, spot.z) instanceof Snowable grass) {
                grass.setSnowy(true);
                region.setBlockData(spot.x, y, spot.z, grass);
            }
        }

        /**
         * Raises the bed of a river until players can walk through, or digs the shore down to it (decision D21).
         * Beside the road, the raised bottom slopes down again.
         */
        private void ford(Spot spot, Hit hit, Land land) {
            int x = spot.x, z = spot.z, water = hit.water;
            if (land.y <= world.getMinHeight() || land.water > water) {
                return;
            }
            boolean road = hit.distance <= HALF_WIDTH, wet = land.water != NONE;
            Palette palette = palette(spot, hit);
            if (!road) {
                int k = raggedEdge(spot, hit) ? 0 : (int) Math.ceil(hit.distance - HALF_WIDTH);
                int top = Math.min(hit.y(), water - 1) - k;
                if (!wet && land.y >= water) {
                    bank(spot, hit, land);
                } else if (!wet) {
                    raise(spot, land, water, inside(land), land.top); // keeps the water of the ford in
                } else if (land.y < top && top - land.y <= MAX_SHOAL && natural(land.top.getMaterial())) {
                    Material shoal = shoal(spot, palette);
                    raise(spot, land, top, shoal, (k == 0 ? palette.bed(chance(spot, 2)) : shoal).createBlockData());
                    flood(spot, top + 1, land.water);
                }
                return;
            }
            int y = hit.y();
            clear(spot, water + 1, Math.max(water + HEADROOM, land.y - y <= MAX_CUT ? land.y + 1 : 0));
            for (int fill = Math.min(land.y, y - 1); fill < y; fill++) {
                if (fill > land.y || buried(land.top.getMaterial())) {
                    region.setType(x, fill, z, shoal(spot, palette));
                }
            }
            region.setType(x, y, z, palette.bed(chance(spot, 2)));
            flood(spot, y + 1, water);
            BlockFace up = hit.half() ? null : stairs(spot, hit);
            if (hit.half()) {
                region.setBlockData(x, y + 1, z, palette.slab().createBlockData(data -> ((Waterlogged) data).setWaterlogged(wet)));
            } else if (up != null) {
                region.setBlockData(x, y, z, palette.stairs().createBlockData(data -> {
                    ((Stairs) data).setFacing(up);
                    ((Waterlogged) data).setWaterlogged(true);
                }));
            }
        }

        /** Changes in patches of 3 x 3 blocks. */
        private Material shoal(Spot spot, Palette palette) {
            return palette.shoal(chance(new Spot(Math.floorDiv(spot.x, 3), Math.floorDiv(spot.z, 3)), 5));
        }

        private static Material inside(Land land) {
            return buried(land.top.getMaterial()) ? Material.DIRT : land.top.getMaterial();
        }

        private void raise(Spot spot, Land land, int to, Material inside, BlockData top) {
            for (int y = land.y; y < to; y++) {
                region.setType(spot.x, y, spot.z, inside);
            }
            region.setBlockData(spot.x, to, spot.z, top);
        }

        /** Fills a column with still water; plants growing there go. */
        private void flood(Spot spot, int from, int to) {
            for (int y = from; y <= to; y++) {
                if (region.getType(spot.x, y, spot.z) != Material.WATER) {
                    region.setType(spot.x, y, spot.z, Material.WATER);
                }
            }
        }

        /** One column of a pier: slabs just above the water, on posts that stand on the bottom (decision D21). */
        private void dock(Spot spot, Deck deck, Land land) {
            int x = spot.x, z = spot.z, water = deck.pier.water();
            if (land.y <= world.getMinHeight() || land.water > water) {
                return;
            }
            String biome = deck.pier.biome();
            Palette palette = Palette.of(biome.substring(biome.indexOf(':') + 1));
            clear(spot, water + 1, Math.max(water + 1 + HEADROOM, land.y - water <= MAX_CUT ? land.y + 1 : 0));
            if (land.y >= water && buried(region.getType(x, water, z))) {
                region.setType(x, water, z, Material.DIRT);
            }
            if (deck.part != Pier.Part.DECK) {
                for (int y = land.y + 1; y <= water; y++) {
                    region.setType(x, y, z, palette.post());
                }
            }
            region.setType(x, water + 1, z, deck.part == Pier.Part.BOLLARD ? palette.post() : palette.deckSlab());
        }

        private boolean raggedEdge(Spot spot, Hit hit) {
            return hit.distance <= EDGE && chance(spot, 1) <= 0.35;
        }

        private void road(Spot spot, Hit hit, Land land) {
            int x = spot.x, z = spot.z, y = hit.y();
            if (land.y <= world.getMinHeight() || land.water > y) {
                return;
            }
            Palette palette = palette(spot, hit);
            BlockFace up = hit.half() ? null : stairs(spot, hit);
            boolean high = land.y < y - MAX_FILL, deck = high && hit.gentle;
            int top = y + HEADROOM + (hit.half() ? 1 : 0);
            clear(spot, y + 1, land.y - y <= MAX_CUT ? Math.max(top, land.y + 1) : top); // one more, for a tree on top
            if (high && !deck) {
                for (int fill = land.y < y - MAX_WALL ? y - ARCH : land.y + 1; fill < y; fill++) {
                    region.setType(x, fill, z, palette.wall());
                }
            } else if (!deck) {
                // Grass, paths and the like do not belong under other blocks.
                for (int fill = Math.min(land.y, y - 1); fill < y; fill++) {
                    if (fill > land.y || fill == land.y && buried(land.top.getMaterial()) || !region.getType(x, fill, z).isSolid()) {
                        region.setType(x, fill, z, palette.filler());
                    }
                }
            }
            if (up != null) {
                region.setBlockData(x, y, z, (deck ? palette.deckStairs() : palette.stairs()).createBlockData(data -> {
                    ((Stairs) data).setFacing(up);
                    ((Waterlogged) data).setWaterlogged(land.water == y);
                }));
            } else if (deck) {
                region.setType(x, y, z, palette.deck());
            } else {
                region.setType(x, y, z, high ? palette.wall() : hit.half() ? palette.filler() : surface(spot, palette));
            }
            if (hit.half()) {
                region.setType(x, y + 1, z, deck ? palette.deckSlab() : palette.slab());
            }
        }

        /** The side to which stairs go up, or null if the road is not one block lower on any side. */
        private BlockFace stairs(Spot spot, Hit hit) {
            BlockFace best = null;
            double most = 0;
            for (BlockFace face : new BlockFace[]{BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST}) {
                Hit lower = hits.get(new Spot(spot.x - face.getModX(), spot.z - face.getModZ()));
                if (lower == null || lower.distance > HALF_WIDTH || lower.height != hit.height - 2) {
                    continue;
                }
                double along = Math.abs(face.getModX() * hit.dirX + face.getModZ() * hit.dirZ);
                if (best == null || along > most) {
                    best = face;
                    most = along;
                }
            }
            return best;
        }

        /** Slopes the land beside the road one block up or down for every block further away. */
        private void bank(Spot spot, Hit hit, Land land) {
            int x = spot.x, z = spot.z, k = (int) Math.ceil(hit.distance - HALF_WIDTH);
            int low = hit.y() - k, high = hit.y() + k;
            if (land.water != NONE || !natural(land.top.getMaterial()) || land.y >= low && land.y <= high) {
                return;
            }
            if (land.y > high && land.y - high <= MAX_CUT && !waterBeside(spot, high)) {
                boolean snow = region.getType(x, land.y + 1, z) == Material.SNOW;
                clear(spot, high + 1, land.y + 1); // one more, for a tree on top
                region.setBlockData(x, high, z, land.top);
                if (snow) {
                    region.setType(x, high + 1, z, Material.SNOW);
                }
            } else if (land.y < low && low - land.y <= MAX_FILL && !TreeCutter.isTrunk(region.getType(x, land.y + 1, z))) {
                boolean snow = region.getType(x, land.y + 1, z) == Material.SNOW;
                clear(spot, land.y + 1, low);
                Material inside = inside(land);
                for (int y = land.y; y < low; y++) {
                    region.setType(x, y, z, inside);
                }
                region.setBlockData(x, low, z, land.top);
                if (snow && region.getType(x, low + 1, z).isAir()) {
                    region.setType(x, low + 1, z, Material.SNOW);
                }
            }
        }

        /** Digging here would open the side of a pond. Only this chunk counts: a neighbour may or may not have its road yet. */
        private boolean waterBeside(Spot spot, int above) {
            for (int[] d : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                Land beside = before.get(new Spot(spot.x + d[0], spot.z + d[1]));
                if (beside != null && beside.water > above) {
                    return true;
                }
            }
            return false;
        }

        /** Empties a column between two heights, and removes trees standing there and plants just above. */
        private void clear(Spot spot, int from, int to) {
            for (int y = from; y < world.getMaxHeight() && (y <= to || isPlant(region.getType(spot.x, y, spot.z))); y++) {
                if (TreeCutter.isTrunk(region.getType(spot.x, y, spot.z))) {
                    trees.fell(spot.x, y, spot.z);
                }
                if (!region.getType(spot.x, y, spot.z).isAir()) {
                    region.setType(spot.x, y, spot.z, Material.AIR);
                    trees.dropSnow(spot.x, y + 1, spot.z);
                }
            }
        }

        /** Removes leaves and plants from the headroom, also over road in neighbouring chunks. */
        private void clearOverhang(Spot spot, int floor) {
            for (int y = floor + 1; y <= floor + HEADROOM + 1 && y < world.getMaxHeight(); y++) {
                Material block = region.getType(spot.x, y, spot.z);
                if (block == Material.SNOW && isGround(region.getType(spot.x, y - 1, spot.z))) {
                    continue; // lies on the land beside the road
                }
                if (TreeCutter.isFoliage(block) || isPlant(block)) {
                    region.setType(spot.x, y, spot.z, Material.AIR);
                    trees.dropSnow(spot.x, y + 1, spot.z);
                }
            }
        }

        /** Materials change with the biome, with a few blocks of mixing at the border. */
        private Palette palette(Spot spot, Hit hit) {
            int x = Math.clamp(spot.x + (int) Math.floor(chance(spot, 3) * 9) - 4, x0 - OVERHANG, x0 + 15 + OVERHANG);
            int z = Math.clamp(spot.z + (int) Math.floor(chance(spot, 4) * 9) - 4, z0 - OVERHANG, z0 + 15 + OVERHANG);
            return Palette.of(region.getComputedBiome(x, hit.y(), z).getKey().getKey());
        }

        private Material surface(Spot spot, Palette palette) {
            return surfaces.get(palette.group()).pick(chance(spot, 2));
        }

        private double chance(Spot spot, int salt) {
            return RoadPopulator.chance(world, spot.x, spot.z, salt);
        }
    }

    /** A number from 0 to 1 that is always the same for the same place. */
    static double chance(WorldInfo world, int x, int z, int salt) {
        long h = world.getSeed() + x * 341873128712L + z * 132897987541L + salt * 0x9E3779B97F4A7C15L;
        h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
        h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
        return ((h ^ (h >>> 31)) >>> 11) * 0x1.0p-53;
    }

    /** The highest block that is part of the land itself, not of a tree or plant. */
    static Land land(WorldInfo world, LimitedRegion region, int x, int z) {
        int y = Math.min(region.getHighestBlockYAt(x, z), world.getMaxHeight() - 1), water = NONE;
        while (y > world.getMinHeight() && !isGround(region.getType(x, y, z))) {
            if (water == NONE && isFluid(region.getType(x, y, z))) {
                water = y;
            }
            y--;
        }
        return new Land(y, region.getBlockData(x, y, z), water);
    }

    /** Blocks that only belong on top of the land. */
    private static boolean buried(Material m) {
        return switch (m) {
            case GRASS_BLOCK, PODZOL, MYCELIUM, DIRT_PATH -> true;
            default -> false;
        };
    }

    /** Blocks the land itself is made of. Anything else beside the road was built and is left alone. */
    static boolean natural(Material m) {
        return switch (m) {
            // Listed by name: the game's own group for dirt no longer includes grass.
            case GRASS_BLOCK, PODZOL, MYCELIUM, DIRT, COARSE_DIRT, ROOTED_DIRT, MOSS_BLOCK, PALE_MOSS_BLOCK -> true;
            case SAND, RED_SAND, SANDSTONE, RED_SANDSTONE, GRAVEL, CLAY, SNOW_BLOCK, POWDER_SNOW, CALCITE, TERRACOTTA, MUD -> true;
            default -> Tag.BASE_STONE_OVERWORLD.isTagged(m) || Tag.TERRACOTTA.isTagged(m)
                || Tag.COAL_ORES.isTagged(m) || Tag.IRON_ORES.isTagged(m) || Tag.COPPER_ORES.isTagged(m) || Tag.EMERALD_ORES.isTagged(m);
        };
    }

    /** Water, lava and ice, including plants that only grow under water. */
    static boolean isFluid(Material m) {
        return switch (m) {
            case WATER, LAVA, BUBBLE_COLUMN, SEAGRASS, TALL_SEAGRASS, KELP, KELP_PLANT, SEA_PICKLE -> true;
            default -> Tag.ICE.isTagged(m);
        };
    }

    private static boolean isGround(Material m) {
        return m.isSolid() && !TreeCutter.isTrunk(m) && !TreeCutter.isFoliage(m) && !isPlant(m) && !Tag.ICE.isTagged(m);
    }

    static boolean isPlant(Material m) {
        if (isFluid(m)) {
            return false;
        }
        return switch (m) {
            case AIR, CAVE_AIR -> false;
            case CACTUS, BAMBOO, BAMBOO_SAPLING, PUMPKIN, MELON, SNOW, SUGAR_CANE, SWEET_BERRY_BUSH -> true;
            default -> !m.isSolid();
        };
    }
}
