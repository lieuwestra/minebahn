package dev.minebahn.build;

import org.bukkit.Material;

import static org.bukkit.Material.*;

/**
 * The blocks a road is made of in one group of biomes.
 *
 * @param common   most of the surface: 7 in 10 blocks
 * @param second   2 in 10 blocks
 * @param rare     1 in 10 blocks
 * @param slab     half steps
 * @param stairs   whole steps
 * @param filler   raises the road above the land, and lies under slabs and stairs
 * @param deck     planks over a hole, with matching steps
 * @param post     carries a dock
 */
record Palette(Material common, Material second, Material rare, Material slab, Material stairs, Material filler,
               Material deck, Material deckSlab, Material deckStairs, Material post) {

    private static final Palette DEFAULT = new Palette(DIRT_PATH, COARSE_DIRT, GRAVEL, COBBLESTONE_SLAB, COBBLESTONE_STAIRS, DIRT,
        OAK_PLANKS, OAK_SLAB, OAK_STAIRS, OAK_LOG);
    private static final Palette TAIGA = new Palette(DIRT_PATH, COARSE_DIRT, GRAVEL, COBBLESTONE_SLAB, COBBLESTONE_STAIRS, DIRT,
        SPRUCE_PLANKS, SPRUCE_SLAB, SPRUCE_STAIRS, SPRUCE_LOG);
    private static final Palette SAVANNA = new Palette(DIRT_PATH, COARSE_DIRT, GRAVEL, COBBLESTONE_SLAB, COBBLESTONE_STAIRS, DIRT,
        ACACIA_PLANKS, ACACIA_SLAB, ACACIA_STAIRS, ACACIA_LOG);
    private static final Palette SAND = new Palette(SMOOTH_SANDSTONE, SANDSTONE, CUT_SANDSTONE, SMOOTH_SANDSTONE_SLAB, SMOOTH_SANDSTONE_STAIRS, SANDSTONE,
        OAK_PLANKS, OAK_SLAB, OAK_STAIRS, OAK_LOG);
    private static final Palette BADLANDS = new Palette(SMOOTH_RED_SANDSTONE, RED_SANDSTONE, CUT_RED_SANDSTONE, SMOOTH_RED_SANDSTONE_SLAB,
        SMOOTH_RED_SANDSTONE_STAIRS, RED_SANDSTONE, OAK_PLANKS, OAK_SLAB, OAK_STAIRS, OAK_LOG);
    private static final Palette SNOW = new Palette(GRAVEL, PACKED_MUD, COBBLESTONE, COBBLESTONE_SLAB, COBBLESTONE_STAIRS, DIRT,
        SPRUCE_PLANKS, SPRUCE_SLAB, SPRUCE_STAIRS, SPRUCE_LOG);
    private static final Palette ROCK = new Palette(GRAVEL, COBBLESTONE, STONE, COBBLESTONE_SLAB, COBBLESTONE_STAIRS, STONE,
        SPRUCE_PLANKS, SPRUCE_SLAB, SPRUCE_STAIRS, SPRUCE_LOG);

    /** Without coarse dirt, which the moss of a pale garden grows over. */
    private static final Palette PALE = new Palette(DIRT_PATH, GRAVEL, PACKED_MUD, COBBLESTONE_SLAB, COBBLESTONE_STAIRS, DIRT,
        PALE_OAK_PLANKS, PALE_OAK_SLAB, PALE_OAK_STAIRS, PALE_OAK_LOG);

    /** @param biome key without namespace, such as {@code snowy_plains} */
    static Palette of(String biome) {
        if (biome.contains("badlands")) {
            return BADLANDS;
        }
        if (biome.equals("desert") || biome.equals("beach")) {
            return SAND;
        }
        if (biome.contains("savanna")) {
            return SAVANNA;
        }
        if (biome.contains("peaks") || biome.contains("windswept") || biome.equals("stony_shore")) {
            return ROCK;
        }
        if (biome.contains("snowy") || biome.contains("frozen") || biome.equals("ice_spikes") || biome.equals("grove")) {
            return SNOW;
        }
        return biome.contains("taiga") ? TAIGA : biome.equals("pale_garden") ? PALE : DEFAULT;
    }

    /** Carries steep road high above the land. */
    Material wall() {
        return filler == DIRT ? COBBLESTONE : filler;
    }

    /** The bed of a ford. */
    Material bed(double roll) {
        if (filler == SANDSTONE || filler == RED_SANDSTONE) {
            return roll < 0.6 ? filler : common;
        }
        return roll < 0.6 ? GRAVEL : roll < 0.85 ? COBBLESTONE : MOSSY_COBBLESTONE;
    }

    /**
     * Raises the bottom of a river up to a ford. Not the material that is found there: vanilla scatters patches of clay
     * and sand over river bottoms in an order that differs, but leaves these materials alone.
     */
    Material shoal(double roll) {
        return filler == SANDSTONE ? Material.SAND : filler == RED_SANDSTONE ? RED_SAND : roll < 0.75 ? GRAVEL : Material.SAND;
    }

    Material surface(double roll) {
        return roll < 0.7 ? common : roll < 0.9 ? second : rare;
    }
}
