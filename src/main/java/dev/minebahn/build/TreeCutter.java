package dev.minebahn.build;

import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.generator.LimitedRegion;
import org.bukkit.generator.WorldInfo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Removes a whole tree instead of leaving a floating crown. */
final class TreeCutter {

    /** How far a tree may spread sideways from the trunk that stands on the road. */
    private static final int SPREAD = 7;
    /** Leaves this close to another trunk belong to that tree and stay. */
    private static final int NEAR_TRUNK = 3;
    private static final int MAX_TRUNK = 400;

    private record Block(int x, int y, int z) {}

    record Column(int x, int z) {}

    private final WorldInfo world;
    private final LimitedRegion region;
    private final Set<String> excludedBiomes;
    private final Set<Column> keep;
    private final Set<Column> uncovered = new LinkedHashSet<>();

    /** @param keep columns with a marker: its post is made of logs too, but does not belong to the tree beside it */
    TreeCutter(WorldInfo world, LimitedRegion region, Set<String> excludedBiomes, Set<Column> keep) {
        this.world = world;
        this.region = region;
        this.excludedBiomes = excludedBiomes;
        this.keep = keep;
    }

    static boolean isTrunk(Material m) {
        return Tag.LOGS.isTagged(m) || m == Material.MUSHROOM_STEM || m == Material.MANGROVE_ROOTS;
    }

    static boolean isFoliage(Material m) {
        return switch (m) {
            case BROWN_MUSHROOM_BLOCK, RED_MUSHROOM_BLOCK, VINE, BEE_NEST, COCOA, PALE_HANGING_MOSS -> true;
            default -> Tag.LEAVES.isTagged(m);
        };
    }

    void fell(int x, int y, int z) {
        Set<Block> trunk = connected(new Block(x, y, z), List.of(), x, z, true, MAX_TRUNK);
        Set<Block> crown = connected(null, trunk, x, z, false, 4000);
        trunk.forEach(this::remove);
        for (Block leaf : crown) {
            if (!nearOtherTrunk(leaf)) {
                remove(leaf);
            }
        }
    }

    /** Runs after the felled trunk is gone, so any trunk still found belongs to another tree. */
    private boolean nearOtherTrunk(Block leaf) {
        for (int dx = -NEAR_TRUNK; dx <= NEAR_TRUNK; dx++) {
            for (int dz = -NEAR_TRUNK; dz <= NEAR_TRUNK; dz++) {
                for (int dy = -2; dy <= 1; dy++) {
                    Block near = new Block(leaf.x + dx, leaf.y + dy, leaf.z + dz);
                    if (Math.abs(dx) + Math.abs(dz) <= NEAR_TRUNK + 1 && inside(near) && isTrunk(type(near))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private Set<Block> connected(Block start, Iterable<Block> starts, int centerX, int centerZ, boolean trunk, int max) {
        Set<Block> seen = new HashSet<>();
        Deque<Block> open = new ArrayDeque<>();
        List<Block> from = new ArrayList<>();
        starts.forEach(from::add);
        if (start != null) {
            seen.add(start);
            open.add(start);
        }
        from.forEach(open::add);
        while (!open.isEmpty() && seen.size() < max) {
            Block at = open.poll();
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        // Leaves only connect face to face; trunks and branches also diagonally.
                        if (!trunk && Math.abs(dx) + Math.abs(dy) + Math.abs(dz) != 1) {
                            continue;
                        }
                        Block next = new Block(at.x + dx, at.y + dy, at.z + dz);
                        if (Math.abs(next.x - centerX) > SPREAD || Math.abs(next.z - centerZ) > SPREAD || seen.contains(next) || !inside(next)) {
                            continue;
                        }
                        Material m = type(next);
                        if (trunk ? isTrunk(m) && !keep.contains(new Column(next.x, next.z)) : isFoliage(m)) {
                            seen.add(next);
                            open.add(next);
                        }
                    }
                }
            }
        }
        return seen;
    }

    private boolean inside(Block b) {
        return b.y >= world.getMinHeight() && b.y < world.getMaxHeight() && region.isInRegion(b.x, b.y, b.z);
    }

    private Material type(Block b) {
        return region.getType(b.x, b.y, b.z);
    }

    private void remove(Block b) {
        if (!excludedBiomes.contains(region.getComputedBiome(b.x, b.y, b.z).getKey().toString())) {
            region.setType(b.x, b.y, b.z, Material.AIR);
            dropSnow(b.x, b.y + 1, b.z);
        }
    }

    /** Call this for the place above every block that is taken away: snow lies on leaves too, and must not stay in the air. */
    void dropSnow(int x, int y, int z) {
        if (y < world.getMaxHeight() && region.getType(x, y, z) == Material.SNOW) {
            region.setType(x, y, z, Material.AIR);
            uncovered.add(new Column(x, z));
        }
    }

    /** Where snow was dropped from a tree. The land below had none, because the tree kept it off. */
    Set<Column> uncovered() {
        return uncovered;
    }
}
