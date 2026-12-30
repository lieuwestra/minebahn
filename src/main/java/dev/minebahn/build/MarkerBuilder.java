package dev.minebahn.build;

import dev.minebahn.build.RoadPopulator.Land;
import dev.minebahn.plan.Marker;
import org.bukkit.Axis;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.MultipleFacing;
import org.bukkit.block.data.Orientable;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.block.data.type.Campfire;
import org.bukkit.block.data.type.Lantern;
import org.bukkit.block.data.type.TrapDoor;
import org.bukkit.generator.LimitedRegion;
import org.bukkit.generator.WorldInfo;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Builds the signs along routes without a road (decision D22). Each stands completely inside one chunk, so unlike a road
 * its height can follow the land that is found there.
 */
final class MarkerBuilder {

    private static final BlockFace[] SIDES = {BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST};
    /** Plants are cleared this far around a lantern, and up to this high, so that it can be seen. */
    private static final int CLEARING = 2;
    /** Land this much lower than planned has been taken away by a cave or ravine. */
    private static final int SUNK = 4;
    private static final int TALL = 5;

    /** Where a road, a pier or a house is. */
    interface Taken {
        boolean at(int x, int z);
    }

    private record Place(int x, int z) {
        Place to(BlockFace side) { return new Place(x + side.getModX(), z + side.getModZ()); }
    }

    private record Wood(Material log, Material fence, Material trapdoor) {
        static Wood of(String biome) {
            if (biome.contains("mangrove")) return new Wood(Material.MANGROVE_LOG, Material.MANGROVE_FENCE, Material.MANGROVE_TRAPDOOR);
            if (biome.contains("warm")) return new Wood(Material.BAMBOO_BLOCK, Material.BAMBOO_FENCE, Material.BAMBOO_TRAPDOOR);
            if (biome.contains("cold") || biome.contains("frozen") || biome.contains("snowy") || biome.contains("taiga")) {
                return new Wood(Material.SPRUCE_LOG, Material.SPRUCE_FENCE, Material.SPRUCE_TRAPDOOR);
            }
            return new Wood(Material.OAK_LOG, Material.OAK_FENCE, Material.OAK_TRAPDOOR);
        }
    }

    private final WorldInfo world;
    private final LimitedRegion region;
    private final int x0, z0;
    private final Taken taken;
    /** Unlike the one for roads, this one may take away a tree in a jungle, but only if it stands exactly where the marker goes. */
    private final TreeCutter trees;
    private final Map<Place, Land> lands = new HashMap<>();

    MarkerBuilder(WorldInfo world, LimitedRegion region, int x0, int z0, Taken taken) {
        this.world = world;
        this.region = region;
        this.x0 = x0;
        this.z0 = z0;
        this.taken = taken;
        trees = new TreeCutter(world, region, Set.of(), Set.of());
    }

    void build(Marker marker) {
        lands.clear(); // an earlier marker may have changed the land
        BlockFace ahead = marker.dirX() > 0 ? BlockFace.EAST : marker.dirX() < 0 ? BlockFace.WEST : marker.dirZ() > 0 ? BlockFace.SOUTH : BlockFace.NORTH;
        Wood wood = Wood.of(marker.biome());
        Place at = place(marker);
        if (at == null || land(at).y() <= world.getMinHeight()) {
            return;
        }
        Land land = land(at);
        if (marker.type() == Marker.Type.BEACON) {
            beacon(at, ahead, wood);
            return;
        }
        if (land.water() != RoadPopulator.NONE && land.water() - land.y() > Marker.WADE) {
            beacon(at, ahead, wood); // too deep to stand in
            return;
        }
        clearing(at, top(land));
        clear(at, top(land) + 1, top(land) + TALL);
        if (marker.type() == Marker.Type.PILLAR) {
            pillar(at, land);
        } else {
            post(at, land, ahead, wood, marker.biome().contains("mangrove") ? Material.PACKED_MUD : Material.MOSSY_COBBLESTONE);
        }
    }

    // ---- the three designs -----------------------------------------------------------------------------------

    /** A raft with a tall signal fire, anchored to the bottom. On ice or land, a mound takes the place of the raft. */
    private void beacon(Place at, BlockFace ahead, Wood wood) {
        Land land = land(at);
        int base = Math.max(land.y(), land.water());
        if (base <= world.getMinHeight() || base + 6 >= world.getMaxHeight()) {
            return;
        }
        boolean floating = !region.getType(at.x, base, at.z).isSolid();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                Place place = new Place(at.x + dx, at.z + dz);
                int here = Math.max(land(place).y(), land(place).water());
                clear(place, base + 1, base + 6);
                if (floating && !region.getType(place.x, base, place.z).isSolid()) {
                    region.setBlockData(place.x, base, place.z, wood.log.createBlockData(log -> ((Orientable) log).setAxis(ahead.getModX() != 0 ? Axis.X : Axis.Z)));
                } else if (!floating && here == base && (dx == 0) != (dz == 0)) {
                    region.setType(place.x, base + 1, place.z, Tag.ICE.isTagged(region.getType(place.x, base, place.z)) || region.getType(place.x, base, place.z) == Material.SNOW_BLOCK
                        ? Material.SNOW_BLOCK : Material.MOSSY_COBBLESTONE);
                }
            }
        }
        if (floating) {
            region.setType(at.x, base, at.z, wood.log);
            for (int y = base - 1; y > land.y(); y--) {
                region.setBlockData(at.x, y, at.z, Material.IRON_CHAIN.createBlockData(chain -> ((Waterlogged) chain).setWaterlogged(true)));
            }
        }
        for (int y = base + 1; y <= base + 3; y++) {
            region.setType(at.x, y, at.z, wood.log);
        }
        region.setType(at.x, base + 4, at.z, Material.HAY_BLOCK);
        for (BlockFace side : SIDES) {
            Place basket = at.to(side);
            region.setBlockData(basket.x, base + 4, basket.z, wood.trapdoor.createBlockData(data -> {
                ((TrapDoor) data).setFacing(side);
                ((TrapDoor) data).setOpen(true);
            }));
        }
        // Hay below makes the smoke rise much higher. The game only works that out when a player places the fire.
        region.setBlockData(at.x, base + 5, at.z, Material.CAMPFIRE.createBlockData(data -> ((Campfire) data).setSignalFire(true)));
    }

    /** A wooden post with a lantern hanging from an arm along the route. */
    private void post(Place at, Land land, BlockFace ahead, Wood wood, Material foot) {
        int top = top(land);
        if (land.water() == RoadPopulator.NONE) {
            region.setType(at.x, land.y(), at.z, foot);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    Land beside = land(new Place(at.x + dx, at.z + dz));
                    if (beside.y() == land.y() && beside.water() == RoadPopulator.NONE && isLand(beside.top().getMaterial())
                        && RoadPopulator.chance(world, at.x + dx, at.z + dz, 11) < 0.45) {
                        clear(new Place(at.x + dx, at.z + dz), beside.y() + 1, beside.y());
                        region.setType(at.x + dx, beside.y(), at.z + dz, foot);
                    }
                }
            }
        }
        for (int y = land.y() + 1; y <= top + 4; y++) {
            region.setType(at.x, y, at.z, wood.log);
        }
        Place arm = at.to(ahead);
        clear(arm, top + 1, top + 4);
        region.setBlockData(arm.x, top + 4, arm.z, wood.fence.createBlockData(data -> ((MultipleFacing) data).setFace(ahead.getOppositeFace(), true)));
        region.setBlockData(arm.x, top + 3, arm.z, Material.LANTERN.createBlockData(data -> ((Lantern) data).setHanging(true)));
    }

    /** A weathered stone pillar, in the blocks of a jungle temple. */
    private void pillar(Place at, Land land) {
        int top = top(land);
        for (int y = land.y(); y <= top + 2; y++) {
            region.setType(at.x, y, at.z, RoadPopulator.chance(world, at.x, at.z, 20 + y) < 0.6 ? Material.MOSSY_COBBLESTONE : Material.COBBLESTONE);
        }
        region.setType(at.x, top + 3, at.z, Material.CHISELED_STONE_BRICKS);
        region.setType(at.x, top + 4, at.z, Material.LANTERN);
        for (BlockFace side : SIDES) {
            Place foot = at.to(side);
            Land beside = land(foot);
            if (land.water() == RoadPopulator.NONE && beside.water() == RoadPopulator.NONE && beside.y() == land.y()
                && !TreeCutter.isTrunk(region.getType(foot.x, beside.y() + 1, foot.z))
                && RoadPopulator.chance(world, foot.x, foot.z, 12) < 0.8) { // some have crumbled away
                clear(foot, beside.y() + 1, beside.y() + 1);
                region.setBlockData(foot.x, beside.y() + 1, foot.z, Material.MOSSY_COBBLESTONE_STAIRS.createBlockData(
                    data -> ((Directional) data).setFacing(side.getOppositeFace())));
            }
        }
    }

    // ---- looking at the land ---------------------------------------------------------------------------------

    /**
     * The planned place, unless a ravine or cave took the ground away there: then the closest place in this chunk that still has it.
     * The plan already keeps markers away from their own road; this also covers every other road. Null if all is taken.
     */
    private Place place(Marker marker) {
        Place best = new Place(marker.x(), marker.z());
        boolean open = open(best);
        if (open && top(land(best)) >= marker.ground() - SUNK) {
            return best;
        }
        int nearest = Integer.MAX_VALUE;
        Place found = open ? best : null;
        for (int x = x0 + CLEARING; x < x0 + 16 - CLEARING; x++) {
            for (int z = z0 + CLEARING; z < z0 + 16 - CLEARING; z++) {
                int far = (x - best.x) * (x - best.x) + (z - best.z) * (z - best.z);
                if (far < nearest && open(new Place(x, z)) && Math.abs(top(land(new Place(x, z))) - marker.ground()) <= SUNK) {
                    nearest = far;
                    found = new Place(x, z);
                }
            }
        }
        return found;
    }

    private boolean open(Place at) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (taken.at(at.x + dx, at.z + dz)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean isLand(Material block) {
        return RoadPopulator.natural(block) || block == Material.MUDDY_MANGROVE_ROOTS;
    }

    private Land land(Place at) {
        return lands.computeIfAbsent(at, p -> RoadPopulator.land(world, region, p.x, p.z));
    }

    /** The highest block of land, water or ice. */
    private static int top(Land land) {
        return Math.max(land.y(), land.water());
    }

    // ---- making room -----------------------------------------------------------------------------------------

    /** Takes away leaves and bamboo that would hide a lantern. Grass and flowers may stay. */
    private void clearing(Place at, int top) {
        for (int dx = -CLEARING; dx <= CLEARING; dx++) {
            for (int dz = -CLEARING; dz <= CLEARING; dz++) {
                if (dx * dx + dz * dz > CLEARING * CLEARING + 1) {
                    continue;
                }
                Place place = new Place(at.x + dx, at.z + dz);
                boolean stalk = false;
                for (int y = top(land(place)) + 1; y < world.getMaxHeight(); y++) {
                    Material block = region.getType(place.x, y, place.z);
                    stalk = block == Material.BAMBOO;
                    if (!stalk && y > top + TALL) {
                        break;
                    }
                    if (stalk || TreeCutter.isFoliage(block) || block == Material.MANGROVE_ROOTS || block == Material.HANGING_ROOTS) {
                        region.setType(place.x, y, place.z, Material.AIR);
                        trees.dropSnow(place.x, y + 1, place.z);
                    }
                }
            }
        }
    }

    /** Empties a column, including a tree or a plant that would lose its lower half. */
    private void clear(Place at, int from, int to) {
        for (int y = from; y < world.getMaxHeight() && (y <= to || RoadPopulator.isPlant(region.getType(at.x, y, at.z))); y++) {
            // The roots of mangroves join many trees together; taking away a few of them is enough.
            if (TreeCutter.isTrunk(region.getType(at.x, y, at.z)) && region.getType(at.x, y, at.z) != Material.MANGROVE_ROOTS) {
                trees.fell(at.x, y, at.z);
            }
            if (!region.getType(at.x, y, at.z).isAir()) {
                region.setType(at.x, y, at.z, Material.AIR);
                trees.dropSnow(at.x, y + 1, at.z);
            }
        }
    }
}
