package dev.minebahn.plan;

import java.util.Set;

/**
 * Everything besides the seed that influences where roads go. Lengths are in blocks.
 *
 * @param beaconDistance       between markers on open water and ice; 12 chunks is the view distance of a new Minecraft client
 * @param lanternDistance      between markers in excluded biomes with an open view, such as a swamp
 * @param lanternDistanceDense the same where trees block the view, such as in a jungle
 */
public record Settings(
    int maxLinkLength,
    int maxLinksPerVillage,
    int waypointsAbove,
    int maxFordWidth,
    int maxFerryLength,
    int villageDockDistance,
    int minPiece,
    int beaconDistance,
    int lanternDistance,
    int lanternDistanceDense,
    Set<String> excludedBiomes
) {
    public static final Settings DEFAULT = new Settings(4000, 3, 2000, 48, 2000, 128, 24, 192, 48, 16, Set.of(
        "minecraft:jungle", "minecraft:sparse_jungle", "minecraft:bamboo_jungle",
        "minecraft:swamp", "minecraft:mangrove_swamp"));
}
