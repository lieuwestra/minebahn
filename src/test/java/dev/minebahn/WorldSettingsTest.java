package dev.minebahn;

import dev.minebahn.build.Palette.Group;
import dev.minebahn.plan.Settings;
import org.bukkit.Material;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldSettingsTest {

    @TempDir Path folder;

    private static WorldSettings read(String text, List<String> problems) throws InvalidConfigurationException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(text);
        return WorldSettings.read(yaml, m -> m != Material.WATER, problems);
    }

    @Test
    void theConfigInTheJarHoldsTheStandardValues() throws Exception {
        List<String> problems = new ArrayList<>();
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(
            new InputStreamReader(WorldSettings.class.getResourceAsStream("/config.yml"), StandardCharsets.UTF_8));
        WorldSettings fromJar = WorldSettings.read(yaml, m -> true, problems);
        assertEquals(List.of(), problems);
        assertEquals(read("", problems), fromJar);
        assertEquals(Settings.DEFAULT, fromJar.routes());
        // A setting that is missing in the file would go unnoticed above.
        WorldSettings.read(yaml, m -> true, problems).save(folder.resolve("s.yml"));
        YamlConfiguration saved = YamlConfiguration.loadConfiguration(folder.resolve("s.yml").toFile());
        for (String key : saved.getKeys(true)) {
            assertTrue(yaml.contains(key), "config.yml lacks " + key);
        }
        for (String key : yaml.getKeys(true)) {
            assertTrue(saved.contains(key) || key.equals("worlds"), "a world does not keep " + key);
        }
    }

    @Test
    void aWorldGetsBackWhatItSaved() throws Exception {
        List<String> problems = new ArrayList<>();
        WorldSettings settings = read("""
            network: {max-link-length: 3000, waypoints-above: 1500, max-links-per-village: 2, excluded-biomes: [swamp, 'terra:bog']}
            water: {max-ford-width: 0, max-ferry-length: 0, village-dock-distance: 0}
            markers: {water: 0, open: 32, dense: 0}
            road:
              materials:
                default: {minecraft:stone_bricks: 3, cracked_stone_bricks: 1}
                sand: {sandstone: 1}
            """, problems);
        assertEquals(List.of(), problems);
        assertEquals(Set.of("minecraft:swamp", "terra:bog"), settings.routes().excludedBiomes());
        assertEquals(0, settings.routes().beaconDistance());
        assertEquals(Material.STONE_BRICKS, settings.surfaces().get(Group.DEFAULT).parts().getFirst().block());
        assertEquals(Group.SNOWY.usual(), settings.surfaces().get(Group.SNOWY));
        Path file = folder.resolve("minebahn/settings.yml");
        settings.save(file);
        WorldSettings again = WorldSettings.load(file, m -> true);
        assertEquals(settings, again);
        assertEquals(settings.routes().fingerprint(), again.routes().fingerprint());
    }

    @Test
    void mistakesInTheConfigAreReportedAndReplaced() throws Exception {
        List<String> problems = new ArrayList<>();
        WorldSettings settings = read("""
            network: {max-link-length: 100000, max-links-per-village: many, excluded-biomes: [Jungle!]}
            water: {max-ford-width: 12.5}
            markers: {water: 20}
            road: {materials: {default: {water: 5, dirt_paht: 2}, sand: sandstone, rocky: {stone: -1}}}
            """, problems);
        assertEquals(9, problems.size(), String.join("\n", problems));
        assertEquals(Settings.DEFAULT.maxLinkLength(), settings.routes().maxLinkLength());
        assertEquals(Settings.DEFAULT.beaconDistance(), settings.routes().beaconDistance());
        assertEquals(Group.DEFAULT.usual(), settings.surfaces().get(Group.DEFAULT));
    }

    @Test
    void aWorldWithDamagedSettingsIsNotGuessedAt() throws IOException {
        Path file = folder.resolve("settings.yml");
        Files.writeString(file, "network:\n  max-link-length: far\n");
        assertTrue(assertThrows(IOException.class, () -> WorldSettings.load(file, m -> true)).getMessage().contains("max-link-length"));
        Files.writeString(file, "network: [\n");
        assertThrows(IOException.class, () -> WorldSettings.load(file, m -> true));
    }
}
