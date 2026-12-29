package dev.villageroads.plan;

import java.util.Set;

/** Everything besides the seed that influences where roads go. Lengths are in blocks. */
public record Settings(
    int maxLinkLength,
    int maxLinksPerVillage,
    int waypointsAbove,
    int maxFordWidth,
    int maxFerryLength,
    int villageDockDistance,
    int minPiece,
    Set<String> excludedBiomes
) {
    public static final Settings DEFAULT = new Settings(4000, 3, 2000, 48, 2000, 128, 24, Set.of(
        "minecraft:jungle", "minecraft:sparse_jungle", "minecraft:bamboo_jungle",
        "minecraft:swamp", "minecraft:mangrove_swamp"));
}
