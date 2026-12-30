package dev.minebahn.plan;

import java.util.Set;
import java.util.TreeSet;

/**
 * Everything besides the seed that influences where roads go. Lengths are in blocks.
 *
 * @param villageDockDistance  0 for no docks at villages near the ocean
 * @param minPiece             shorter pieces of road between two gaps are left out
 * @param beaconDistance       between markers on open water and ice, 0 for none; 12 chunks is the view distance of a new Minecraft client
 * @param lanternDistance      between markers in excluded biomes with an open view, such as a swamp; 0 for none
 * @param lanternDistanceDense the same where trees block the view, such as in a jungle; 0 for none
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

    /** The same text for the same settings, in every run. */
    public String fingerprint() {
        return new Settings(maxLinkLength, maxLinksPerVillage, waypointsAbove, maxFordWidth, maxFerryLength, villageDockDistance, minPiece,
            beaconDistance, lanternDistance, lanternDistanceDense, new TreeSet<>(excludedBiomes)).toString();
    }
}
