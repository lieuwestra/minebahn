package dev.minebahn;

import org.bukkit.World;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.stream.Collectors;

public final class Minebahn extends JavaPlugin implements Listener {

    private RoadWorlds worlds;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        YamlConfiguration config = new YamlConfiguration();
        String version;
        try {
            config.loadFromString(Files.readString(getDataPath().resolve("config.yml")));
            version = loadCode();
        } catch (IOException | InvalidConfigurationException | ClassNotFoundException e) {
            getSLF4JLogger().error("NO ROADS in new chunks until this is solved and the server restarted", e);
            return;
        }
        List<String> problems = new ArrayList<>();
        WorldSettings settings = WorldSettings.read(config, WorldSettings.SURFACE, problems);
        problems.forEach(problem -> getSLF4JLogger().warn("config.yml: {}", problem));

        worlds = new RoadWorlds(getSLF4JLogger(), Set.copyOf(config.getStringList("worlds")), settings, version);
        getServer().getPluginManager().registerEvents(worlds, this);
        getServer().getPluginManager().registerEvents(this, this);
        RoadsCommand roads = new RoadsCommand(this, worlds, settings.routes());
        getCommand("roads").setExecutor(roads);
        getCommand("roads").setTabCompleter(roads);
    }

    /**
     * Loads every class, because the server finishes some chunks after it has closed this plugin's jar.
     *
     * @return a text that is different for every version of the code
     */
    private String loadCode() throws IOException, ClassNotFoundException {
        try (JarFile jar = new JarFile(getFile())) {
            for (var entry : (Iterable<java.util.jar.JarEntry>) jar.stream()::iterator) {
                if (entry.getName().endsWith(".class")) {
                    Class.forName(entry.getName().replace(".class", "").replace('/', '.'), true, getClassLoader());
                }
            }
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(hash.digest(Files.readAllBytes(getFile().toPath())));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every Java has it
        }
    }

    @EventHandler
    public void onLoad(ServerLoadEvent event) {
        if (event.getType() == ServerLoadEvent.LoadType.STARTUP) {
            worlds.reportMissing(getServer().getWorlds().stream().map(World::getName).collect(Collectors.toSet()));
        }
    }

    @Override
    public void onDisable() {
        if (worlds != null) {
            worlds.stop();
        }
    }
}
