package dev.minebahn.build;

import org.bukkit.Material;

import java.util.List;

/** Blocks with how often each is used, such as 7 dirt path to 2 coarse dirt and 1 gravel. */
public record Mix(List<Part> parts) {

    public record Part(Material block, int share) {}

    public Mix {
        parts = List.copyOf(parts);
    }

    static Mix of(Material common, int a, Material second, int b, Material rare, int c) {
        return new Mix(List.of(new Part(common, a), new Part(second, b), new Part(rare, c)));
    }

    /** @param roll from 0 to 1 */
    Material pick(double roll) {
        double all = 0, passed = 0;
        for (Part part : parts) {
            all += part.share;
        }
        for (Part part : parts) {
            passed += part.share;
            if (roll < passed / all) {
                return part.block;
            }
        }
        return parts.getLast().block;
    }
}
