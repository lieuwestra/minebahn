package dev.villageroads;

import dev.villageroads.probe.FeasibilityProbe;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashSet;
import java.util.Set;

public final class VillageRoads extends JavaPlugin implements Listener {

    private RoadWorlds worlds;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        Set<String> names = new HashSet<>(getConfig().getStringList("worlds"));
        if (System.getProperty("villageroads.probe") != null) {
            names.addAll(FeasibilityProbe.ROAD_WORLDS);
        }
        worlds = new RoadWorlds(this, names);
        getServer().getPluginManager().registerEvents(worlds, this);

        RoadsCommand roads = new RoadsCommand(this, worlds);
        getCommand("roads").setExecutor(roads);
        getCommand("roads").setTabCompleter(roads);

        String parts = System.getProperty("villageroads.probe");
        if (parts == null) {
            return;
        }
        FeasibilityProbe probe = new FeasibilityProbe(this, parts);
        getServer().getPluginManager().registerEvents(probe, this);
        getServer().getPluginManager().registerEvents(new Listener() {
            @EventHandler
            public void onLoad(ServerLoadEvent event) {
                try {
                    probe.start(getServer().getWorlds().getFirst());
                } catch (Throwable e) {
                    getSLF4JLogger().error("PROBE could not start", e);
                    getServer().shutdown();
                }
            }
        }, this);
    }

    @Override
    public void onDisable() {
        worlds.stop();
    }
}
