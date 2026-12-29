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
 */
record Palette(Material common, Material second, Material rare, Material slab, Material stairs, Material filler,
               Material deck, Material deckSlab, Material deckStairs) {

    private static final Palette DEFAULT = new Palette(DIRT_PATH, COARSE_DIRT, GRAVEL, COBBLESTONE_SLAB, COBBLESTONE_STAIRS, DIRT,
        OAK_PLANKS, OAK_SLAB, OAK_STAIRS);
    private static final Palette TAIGA = new Palette(DIRT_PATH, COARSE_DIRT, GRAVEL, COBBLESTONE_SLAB, COBBLESTONE_STAIRS, DIRT,
        SPRUCE_PLANKS, SPRUCE_SLAB, SPRUCE_STAIRS);
    private static final Palette SAVANNA = new Palette(DIRT_PATH, COARSE_DIRT, GRAVEL, COBBLESTONE_SLAB, COBBLESTONE_STAIRS, DIRT,
        ACACIA_PLANKS, ACACIA_SLAB, ACACIA_STAIRS);
    private static final Palette SAND = new Palette(SMOOTH_SANDSTONE, SANDSTONE, CUT_SANDSTONE, SMOOTH_SANDSTONE_SLAB, SMOOTH_SANDSTONE_STAIRS, SANDSTONE,
        OAK_PLANKS, OAK_SLAB, OAK_STAIRS);
    private static final Palette BADLANDS = new Palette(SMOOTH_RED_SANDSTONE, RED_SANDSTONE, CUT_RED_SANDSTONE, SMOOTH_RED_SANDSTONE_SLAB,
        SMOOTH_RED_SANDSTONE_STAIRS, RED_SANDSTONE, OAK_PLANKS, OAK_SLAB, OAK_STAIRS);
    private static final Palette SNOW = new Palette(GRAVEL, PACKED_MUD, COBBLESTONE, COBBLESTONE_SLAB, COBBLESTONE_STAIRS, DIRT,
        SPRUCE_PLANKS, SPRUCE_SLAB, SPRUCE_STAIRS);
    private static final Palette ROCK = new Palette(GRAVEL, COBBLESTONE, STONE, COBBLESTONE_SLAB, COBBLESTONE_STAIRS, STONE,
        SPRUCE_PLANKS, SPRUCE_SLAB, SPRUCE_STAIRS);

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
        return biome.contains("taiga") ? TAIGA : DEFAULT;
    }

    /** Carries steep road high above the land. */
    Material wall() {
        return filler == DIRT ? COBBLESTONE : filler;
    }

    Material surface(double roll) {
        return roll < 0.7 ? common : roll < 0.9 ? second : rare;
    }
}
