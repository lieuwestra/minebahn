package dev.villageroads;

import dev.villageroads.build.RoadPopulator;
import dev.villageroads.plan.NetworkPlanner;
import dev.villageroads.plan.RoadIndex;
import dev.villageroads.plan.Settings;
import dev.villageroads.terrain.PaperTerrainOracle;
import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.WorldInitEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/** Switches road generation on for the configured worlds, before their first chunk generates. */
public final class RoadWorlds implements Listener {

    private final JavaPlugin plugin;
    private final Set<String> names;
    private final Map<UUID, NetworkPlanner> planners = new ConcurrentHashMap<>();
    private final ExecutorService background = Executors.newFixedThreadPool(2,
        Thread.ofPlatform().daemon().priority(Thread.MIN_PRIORITY).name("roads-ahead-", 0).factory());

    RoadWorlds(JavaPlugin plugin, Set<String> names) {
        this.plugin = plugin;
        this.names = names;
    }

    @EventHandler
    public void onInit(WorldInitEvent event) {
        World world = event.getWorld();
        if (!names.contains(world.getName())) {
            return;
        }
        if (world.getEnvironment() != World.Environment.NORMAL || !world.canGenerateStructures()) {
            plugin.getSLF4JLogger().warn("No roads in {}: it is not an overworld with structures", world.getName());
            return;
        }
        PaperTerrainOracle oracle;
        try {
            oracle = new PaperTerrainOracle(world);
        } catch (IllegalStateException e) {
            plugin.getSLF4JLogger().warn("No roads in {}: {}", world.getName(), e.getMessage());
            return;
        }
        NetworkPlanner planner = new NetworkPlanner(oracle, Settings.DEFAULT);
        RoadIndex index = new RoadIndex(planner, this::ahead, (what, why) -> plugin.getSLF4JLogger().error(what, why));
        world.getPopulators().add(new RoadPopulator(index, Settings.DEFAULT.excludedBiomes()));
        planners.put(world.getUID(), planner);
        plugin.getSLF4JLogger().info("New chunks in {} get village roads", world.getName());
    }

    @EventHandler
    public void onUnload(WorldUnloadEvent event) {
        planners.remove(event.getWorld().getUID());
    }

    Optional<NetworkPlanner> planner(World world) {
        return Optional.ofNullable(planners.get(world.getUID()));
    }

    private void ahead(Runnable task) {
        try {
            background.execute(task);
        } catch (RejectedExecutionException ignored) {
            // The server is stopping.
        }
    }

    void stop() {
        background.shutdownNow();
    }
}
