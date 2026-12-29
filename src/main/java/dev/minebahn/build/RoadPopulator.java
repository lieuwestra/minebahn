package dev.minebahn.build;

import dev.minebahn.plan.Road.Kind;
import dev.minebahn.plan.Road.Point;
import dev.minebahn.plan.RoadIndex;
import dev.minebahn.plan.RoadIndex.Piece;
import dev.minebahn.plan.RoadIndex.Work;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.generator.BlockPopulator;
import org.bukkit.generator.LimitedRegion;
import org.bukkit.generator.WorldInfo;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.Set;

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
    private static final int NONE = Integer.MIN_VALUE;

    private record Spot(int x, int z) {}

    /** @param height height of the road in half blocks, see {@link dev.minebahn.plan.Heights} */
    private record Hit(double distance, int height, boolean gentle, double dirX, double dirZ) {
        /** Top full block, with a slab above it if {@link #half}. */
        int y() { return Math.floorDiv(height, 2); }
        boolean half() { return (height & 1) != 0; }
        boolean closerThan(Hit other) {
            return distance != other.distance ? distance < other.distance : height < other.height;
        }
    }

    /** The land in one column as it was before any road; {@code water} is the top of water or lava on it, or {@link #NONE}. */
    private record Land(int y, BlockData top, int water) {}

    private final RoadIndex index;
    private final Set<String> excludedBiomes;

    public RoadPopulator(RoadIndex index, Set<String> excludedBiomes) {
        this.index = index;
        this.excludedBiomes = excludedBiomes;
    }

    @Override
    public void populate(WorldInfo world, Random unused, int chunkX, int chunkZ, LimitedRegion region) {
        Work work = index.at(chunkX, chunkZ);
        if (work.isEmpty()) {
            return;
        }
        int x0 = chunkX * 16, z0 = chunkZ * 16;
        Map<Spot, Hit> hits = new HashMap<>();
        for (Piece piece : work.pieces()) {
            if (piece.b().kind() == Kind.ROAD && piece.a().kind() == Kind.ROAD) {
                cover(piece, x0 - OVERHANG, z0 - OVERHANG, 16 + 2 * OVERHANG, hits);
            }
        }
        hits.entrySet().removeIf(e -> work.mustKeep(e.getKey().x, e.getKey().z) || excluded(region, e.getKey().x, e.getValue().y(), e.getKey().z));
        new Chunk(world, region, hits, x0, z0).build();
    }

    /** Finds the block columns on and beside this piece of road and remembers the closest place on the road for each. */
    private static void cover(Piece piece, int minX, int minZ, int size, Map<Spot, Hit> hits) {
        Point a = piece.a(), b = piece.b();
        double reach = HALF_WIDTH + BANK;
        int fromX = Math.max(minX, (int) Math.floor(Math.min(a.x(), b.x()) - reach)), toX = Math.min(minX + size - 1, (int) Math.floor(Math.max(a.x(), b.x()) + reach));
        int fromZ = Math.max(minZ, (int) Math.floor(Math.min(a.z(), b.z()) - reach)), toZ = Math.min(minZ + size - 1, (int) Math.floor(Math.max(a.z(), b.z()) + reach));
        double dx = b.x() - a.x(), dz = b.z() - a.z(), length = dx * dx + dz * dz;
        for (int x = fromX; x <= toX; x++) {
            for (int z = fromZ; z <= toZ; z++) {
                double px = x + 0.5 - a.x(), pz = z + 0.5 - a.z();
                double t = length == 0 ? 0 : Math.clamp((px * dx + pz * dz) / length, 0, 1);
                double ox = px - t * dx, oz = pz - t * dz, distance = Math.sqrt(ox * ox + oz * oz);
                if (distance <= reach) {
                    hits.merge(new Spot(x, z), new Hit(distance, piece.height(t), piece.gentle(t), dx, dz), (p, q) -> q.closerThan(p) ? q : p);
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
        private final int x0, z0;
        private final TreeCutter trees;
        private final Map<Spot, Land> before = new HashMap<>();

        Chunk(WorldInfo world, LimitedRegion region, Map<Spot, Hit> hits, int x0, int z0) {
            this.world = world;
            this.region = region;
            this.hits = hits;
            this.x0 = x0;
            this.z0 = z0;
            trees = new TreeCutter(world, region, excludedBiomes);
        }

        void build() {
            // Look at everything first: digging and filling must not change what the next column sees.
            for (int x = x0; x < x0 + 16; x++) {
                for (int z = z0; z < z0 + 16; z++) {
                    before.put(new Spot(x, z), land(x, z));
                }
            }
            for (int x = x0; x < x0 + 16; x++) {
                for (int z = z0; z < z0 + 16; z++) {
                    Spot spot = new Spot(x, z);
                    Hit hit = hits.get(spot);
                    if (hit == null) {
                        continue;
                    }
                    Land land = before.get(spot);
                    if (hit.distance <= HALF_WIDTH) {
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
                    clearOverhang(spot, hit);
                }
            });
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
                region.setBlockData(x, y, z, (deck ? palette.deckStairs() : palette.stairs()).createBlockData(data -> ((Stairs) data).setFacing(up)));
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
                Material inside = buried(land.top.getMaterial()) ? Material.DIRT : land.top.getMaterial();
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
                }
            }
        }

        /** Removes leaves and plants from the headroom, also over road in neighbouring chunks. */
        private void clearOverhang(Spot spot, Hit hit) {
            for (int y = hit.y() + 1; y <= hit.y() + HEADROOM + 1 && y < world.getMaxHeight(); y++) {
                Material block = region.getType(spot.x, y, spot.z);
                if (TreeCutter.isFoliage(block) || isPlant(block)) {
                    region.setType(spot.x, y, spot.z, Material.AIR);
                }
            }
        }

        /** The highest block that is part of the land itself, not of a tree or plant. */
        private Land land(int x, int z) {
            int y = Math.min(region.getHighestBlockYAt(x, z), world.getMaxHeight() - 1), water = NONE;
            while (y > world.getMinHeight() && !isGround(region.getType(x, y, z))) {
                if (water == NONE && isFluid(region.getType(x, y, z))) {
                    water = y;
                }
                y--;
            }
            return new Land(y, region.getBlockData(x, y, z), water);
        }

        /** Materials change with the biome, with a few blocks of mixing at the border. */
        private Palette palette(Spot spot, Hit hit) {
            int x = Math.clamp(spot.x + (int) Math.floor(chance(spot, 3) * 9) - 4, x0 - OVERHANG, x0 + 15 + OVERHANG);
            int z = Math.clamp(spot.z + (int) Math.floor(chance(spot, 4) * 9) - 4, z0 - OVERHANG, z0 + 15 + OVERHANG);
            return Palette.of(region.getComputedBiome(x, hit.y(), z).getKey().getKey());
        }

        private Material surface(Spot spot, Palette palette) {
            return palette.surface(chance(spot, 2));
        }

        /** A number from 0 to 1 that is always the same for the same place. */
        private double chance(Spot spot, int salt) {
            long h = world.getSeed() + spot.x * 341873128712L + spot.z * 132897987541L + salt * 0x9E3779B97F4A7C15L;
            h = (h ^ (h >>> 30)) * 0xBF58476D1CE4E5B9L;
            h = (h ^ (h >>> 27)) * 0x94D049BB133111EBL;
            return ((h ^ (h >>> 31)) >>> 11) * 0x1.0p-53;
        }
    }

    /** Blocks that only belong on top of the land. */
    private static boolean buried(Material m) {
        return switch (m) {
            case GRASS_BLOCK, PODZOL, MYCELIUM, DIRT_PATH -> true;
            default -> false;
        };
    }

    /** Blocks the land itself is made of. Anything else beside the road was built and is left alone. */
    private static boolean natural(Material m) {
        return switch (m) {
            // Listed by name: the game's own group for dirt no longer includes grass.
            case GRASS_BLOCK, PODZOL, MYCELIUM, DIRT, COARSE_DIRT, ROOTED_DIRT, MOSS_BLOCK, PALE_MOSS_BLOCK -> true;
            case SAND, RED_SAND, SANDSTONE, RED_SANDSTONE, GRAVEL, CLAY, SNOW_BLOCK, POWDER_SNOW, CALCITE, TERRACOTTA, MUD -> true;
            default -> Tag.BASE_STONE_OVERWORLD.isTagged(m) || Tag.TERRACOTTA.isTagged(m)
                || Tag.COAL_ORES.isTagged(m) || Tag.IRON_ORES.isTagged(m) || Tag.COPPER_ORES.isTagged(m) || Tag.EMERALD_ORES.isTagged(m);
        };
    }

    /** Water, lava and ice, including plants that only grow under water. */
    private static boolean isFluid(Material m) {
        return switch (m) {
            case WATER, LAVA, BUBBLE_COLUMN, SEAGRASS, TALL_SEAGRASS, KELP, KELP_PLANT, SEA_PICKLE -> true;
            default -> Tag.ICE.isTagged(m);
        };
    }

    private static boolean isGround(Material m) {
        return m.isSolid() && !TreeCutter.isTrunk(m) && !TreeCutter.isFoliage(m) && !isPlant(m) && !Tag.ICE.isTagged(m);
    }

    private static boolean isPlant(Material m) {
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
