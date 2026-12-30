package dev.minebahn.probe;

import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Runs the checks named in {@code -Dminebahn.probe}, then stops the server. */
public final class ProbePlugin extends JavaPlugin implements Listener {

    private FeasibilityProbe probe;

    @Override
    public void onEnable() {
        String parts = System.getProperty("minebahn.probe");
        if (parts != null) {
            probe = new FeasibilityProbe(this, parts);
            getServer().getPluginManager().registerEvents(probe, this);
            getServer().getPluginManager().registerEvents(this, this);
        }
    }

    @EventHandler
    public void onLoad(ServerLoadEvent event) {
        try {
            probe.start(getServer().getWorlds().getFirst());
        } catch (Throwable e) {
            getSLF4JLogger().error("PROBE could not start", e);
            getServer().shutdown();
        }
    }
}
