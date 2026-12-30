package dev.minebahn;

import dev.minebahn.build.RoadPopulator;
import dev.minebahn.plan.NetworkPlanner;
import dev.minebahn.plan.RoadIndex;
import dev.minebahn.plan.RouteStore;
import dev.minebahn.terrain.PaperTerrainOracle;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.WorldInitEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

/** Switches road generation on for the configured worlds, before their first chunk generates. */
final class RoadWorlds implements Listener {

    /** A world with roads. */
    record RoadWorld(String name, PaperTerrainOracle oracle, NetworkPlanner planner, RoadIndex index, RouteStore store) {}

    private static final int MAX_REPORTS = 10;

    private final Logger log;
    private final AtomicInteger failures = new AtomicInteger();
    private final Set<String> names;
    private final WorldSettings forNewWorlds;
    private final String version;
    private final Map<UUID, RoadWorld> worlds = new ConcurrentHashMap<>();
    /** Identifies the data packs the server started with. Null before the first world, empty if they cannot be read. */
    private String dataPacks;
    /** Configured worlds that were not seen yet. */
    private final Set<String> missing;
    private final ExecutorService background = Executors.newFixedThreadPool(2,
        Thread.ofPlatform().daemon().priority(Thread.MIN_PRIORITY).name("roads-ahead-", 0).factory());

    /**
     * @param forNewWorlds settings for worlds that have none of their own yet
     * @param version      identifies the code of this plugin; stored routes of another version are not used
     */
    RoadWorlds(Logger log, Set<String> names, WorldSettings forNewWorlds, String version) {
        this.log = log;
        this.names = names;
        this.forNewWorlds = forNewWorlds;
        this.version = version;
        missing = new HashSet<>(names);
    }

    @EventHandler
    public void onInit(WorldInitEvent event) {
        World world = event.getWorld();
        if (dataPacks == null) {
            try {
                dataPacks = PaperTerrainOracle.dataPacks();
            } catch (IOException e) {
                dataPacks = "";
                log.warn("Could not read the data packs, so routes are not stored", e);
            }
        }
        if (!names.contains(world.getName())) {
            return;
        }
        missing.remove(world.getName());
        if (world.getEnvironment() != World.Environment.NORMAL || !world.canGenerateStructures()) {
            log.warn("No roads in {}: it is not an overworld with structures", world.getName());
            return;
        }
        try {
            add(world);
        } catch (IllegalStateException e) {
            log.warn("No roads in {}: {}", world.getName(), e.getMessage());
        } catch (IOException e) {
            log.error("NO ROADS in new chunks of {} until this is solved and the server restarted: {}", world.getName(), e.getMessage());
        }
    }

    private void add(World world) throws IOException {
        PaperTerrainOracle oracle = new PaperTerrainOracle(world);
        Path folder = world.getWorldPath().resolve("minebahn"), file = folder.resolve("settings.yml");
        WorldSettings settings;
        if (Files.exists(file)) {
            settings = WorldSettings.load(file, WorldSettings.SURFACE);
        } else {
            settings = forNewWorlds;
            settings.save(file);
        }
        for (String biome : settings.routes().excludedBiomes()) {
            if (RegistryAccess.registryAccess().getRegistry(RegistryKey.BIOME).get(NamespacedKey.fromString(biome)) == null) {
                log.warn("The settings of {} exclude {}, but there is no such biome", world.getName(), biome);
            }
        }
        RouteStore store = store(folder.resolve("cache/routes.bin"), oracle, settings);
        NetworkPlanner planner = new NetworkPlanner(oracle, settings.routes(), store);
        RoadIndex index = new RoadIndex(planner, this::ahead, this::failed);
        world.getPopulators().add(new RoadPopulator(index, settings.routes().excludedBiomes(), settings.surfaces(), this::failed));
        worlds.put(world.getUID(), new RoadWorld(world.getName(), oracle, planner, index, store));
        log.info("New chunks in {} get village roads; {} routes were planned earlier", world.getName(), store.stats().routes());
    }

    private RouteStore store(Path file, PaperTerrainOracle oracle, WorldSettings settings) {
        if (dataPacks.isEmpty()) {
            return RouteStore.NONE;
        }
        try {
            return RouteStore.open(file, version + " " + oracle.fingerprint(dataPacks) + " " + settings.routes().fingerprint(), log::warn);
        } catch (IOException | RuntimeException e) {
            // Without knowing what the world is made of, old routes cannot be trusted.
            log.warn("Routes are not stored for this world", e);
            return RouteStore.NONE;
        }
    }

    /** A typing mistake in the config would otherwise only show by the lack of roads. */
    void reportMissing(Set<String> loaded) {
        if (!missing.isEmpty()) {
            log.warn("The config lists worlds that are not loaded: {}. Loaded worlds: {}", missing, loaded);
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    public void onUnload(WorldUnloadEvent event) {
        RoadWorld world = worlds.remove(event.getWorld().getUID());
        if (world != null) {
            world.store.close();
        }
    }

    Optional<RoadWorld> get(World world) {
        return Optional.ofNullable(worlds.get(world.getUID()));
    }

    /** By name of the world. */
    Map<String, RoadWorld> all() {
        Map<String, RoadWorld> out = new TreeMap<>();
        worlds.values().forEach(world -> out.put(world.name, world));
        return out;
    }

    /** The land is generated anyway. If everything fails, the first few reports say enough. */
    private void failed(String what, Throwable why) {
        int count = failures.incrementAndGet();
        if (count <= MAX_REPORTS) {
            log.error(what, why);
        }
        if (count == MAX_REPORTS) {
            log.error("Further problems with roads are not reported until the next start");
        }
    }

    private void ahead(Runnable task) {
        try {
            background.execute(task);
        } catch (RejectedExecutionException ignored) {
            // The server is stopping.
        }
    }

    /** Chunks that are being generated are still finished after this, with their roads. */
    void stop() {
        background.shutdownNow();
        worlds.values().forEach(world -> world.store.close());
    }
}
