package dev.minebahn.plan;

/**
 * Shows the way where no road is built (decision D22).
 *
 * @param x      exact place. It comes from the plan alone: even the trees inside one chunk depend on the order in which chunks generate
 * @param ground predicted height of the land or water there
 * @param biome  decides the material
 * @param dirX   direction of the route, along one axis
 */
public record Marker(int x, int z, int ground, Type type, String biome, int dirX, int dirZ) {

    public enum Type {
        /** Tall, with a signal fire: for open water and ice. */
        BEACON,
        /** A post with a hanging lantern: for swamps, and biomes without a design of their own. */
        POST,
        /** Weathered stone with a lantern on top: for jungles. */
        PILLAR
    }

    /** Posts and pillars stand on the bottom of water up to this deep. */
    public static final int WADE = 5;
}
