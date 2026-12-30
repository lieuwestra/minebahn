package dev.minebahn;

import dev.minebahn.build.Mix;
import dev.minebahn.build.Palette.Group;
import dev.minebahn.plan.Settings;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * Everything the owner of a server can choose about the roads of a world. Each world keeps the copy it started with,
 * so that roads which are half explored still fit together after a change of the config (decision D9).
 */
record WorldSettings(Settings routes, Map<Group, Mix> surfaces) {

    /** The blocks that make sense as a road. */
    static final Predicate<Material> SURFACE = m -> m.isBlock() && m.isSolid() && !m.isInteractable();

    /** Distances of 0 switch the marker off. */
    private static final int OFF = 0;

    /**
     * Reads settings, using the standard value for everything that is missing or wrong.
     *
     * @param problems gets a line for everything that is wrong; missing values are fine
     */
    static WorldSettings read(ConfigurationSection yaml, Predicate<Material> usable, List<String> problems) {
        Settings usual = Settings.DEFAULT;
        Reader read = new Reader(yaml, problems);
        return new WorldSettings(new Settings(
            read.number("network.max-link-length", 500, 8000, usual.maxLinkLength()),
            read.number("network.max-links-per-village", 1, 6, usual.maxLinksPerVillage()),
            read.number("network.waypoints-above", 1000, 8000, usual.waypointsAbove()),
            read.number("water.max-ford-width", 0, 96, usual.maxFordWidth()),
            read.number("water.max-ferry-length", 0, 4000, usual.maxFerryLength()),
            read.number("water.village-dock-distance", 0, 256, usual.villageDockDistance()),
            usual.minPiece(),
            read.distance("markers.water", 48, 512, usual.beaconDistance()),
            read.distance("markers.open", 8, 256, usual.lanternDistance()),
            read.distance("markers.dense", 8, 256, usual.lanternDistanceDense()),
            read.biomes("network.excluded-biomes", usual.excludedBiomes())),
            read.surfaces("road.materials", usable));
    }

    private record Reader(ConfigurationSection yaml, List<String> problems) {

        int number(String path, int min, int max, int usual) {
            Object value = yaml.get(path);
            if (value == null) {
                return usual;
            }
            if (value instanceof Integer number && number >= min && number <= max) {
                return number;
            }
            problems.add(path + " is " + value + ", but must be a whole number from " + min + " to " + max + "; the standard value is " + usual);
            return usual;
        }

        int distance(String path, int min, int max, int usual) {
            return Integer.valueOf(OFF).equals(yaml.get(path)) ? OFF : number(path, min, max, usual);
        }

        Set<String> biomes(String path, Set<String> usual) {
            if (yaml.get(path) == null) {
                return usual;
            }
            if (!yaml.isList(path)) {
                problems.add(path + " must be a list of biomes; use [] for none");
                return usual;
            }
            Set<String> out = new TreeSet<>();
            for (String biome : yaml.getStringList(path)) {
                String key = biome.contains(":") ? biome : "minecraft:" + biome;
                if (key.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) {
                    out.add(key);
                } else {
                    problems.add(path + " contains '" + biome + "', which is not a biome such as minecraft:swamp");
                }
            }
            return out;
        }

        Map<Group, Mix> surfaces(String path, Predicate<Material> usable) {
            Map<Group, Mix> out = new EnumMap<>(Group.class);
            for (Group group : Group.values()) {
                String at = path + "." + name(group);
                List<Mix.Part> parts = new ArrayList<>();
                ConfigurationSection blocks = yaml.getConfigurationSection(at);
                if (blocks == null && yaml.get(at) != null) {
                    problems.add(at + " must list blocks with their share, such as gravel: 7");
                }
                for (String name : blocks == null ? Set.<String>of() : blocks.getKeys(false)) {
                    Material block = Material.matchMaterial(name);
                    int share = number(at + "." + name, 0, 1000, 0);
                    if (block == null || !usable.test(block)) {
                        problems.add(at + " contains '" + name + "', which is not a block to walk on");
                    } else if (share > 0) {
                        parts.add(new Mix.Part(block, share));
                    }
                }
                out.put(group, parts.isEmpty() ? group.usual() : new Mix(parts));
            }
            return out;
        }
    }

    private static String name(Group group) {
        return group.name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    /** Reads a settings file. Problems are errors here: with other values, new roads would not fit the existing ones. */
    static WorldSettings load(Path file, Predicate<Material> usable) throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(Files.readString(file));
        } catch (InvalidConfigurationException e) {
            throw new IOException(file + " cannot be read: " + e.getMessage(), e);
        }
        List<String> problems = new ArrayList<>();
        WorldSettings settings = read(yaml, usable, problems);
        if (!problems.isEmpty()) {
            throw new IOException(file + ": " + String.join("; ", problems));
        }
        return settings;
    }

    void save(Path file) throws IOException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.options().setHeader(List.of(
            "The Minebahn settings of this world, copied from the plugin's config when it first got roads.",
            "If you change it, new roads do not fit the existing ones at the edge of explored land.",
            "Keep this file with the world."));
        yaml.set("network.max-link-length", routes.maxLinkLength());
        yaml.set("network.waypoints-above", routes.waypointsAbove());
        yaml.set("network.max-links-per-village", routes.maxLinksPerVillage());
        yaml.set("network.excluded-biomes", List.copyOf(new TreeSet<>(routes.excludedBiomes())));
        yaml.set("water.max-ford-width", routes.maxFordWidth());
        yaml.set("water.max-ferry-length", routes.maxFerryLength());
        yaml.set("water.village-dock-distance", routes.villageDockDistance());
        yaml.set("markers.water", routes.beaconDistance());
        yaml.set("markers.open", routes.lanternDistance());
        yaml.set("markers.dense", routes.lanternDistanceDense());
        surfaces.forEach((group, mix) -> mix.parts().forEach(part ->
            yaml.set("road.materials." + name(group) + "." + part.block().getKey().getKey(), part.share())));
        Files.createDirectories(file.getParent());
        // Never leaves half a file behind.
        Path draft = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(draft, yaml.saveToString(), StandardCharsets.UTF_8);
        Files.move(draft, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
