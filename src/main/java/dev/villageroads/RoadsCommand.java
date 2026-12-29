package dev.villageroads;

import dev.villageroads.map.RoadMap;
import dev.villageroads.plan.NetworkPlanner;
import dev.villageroads.plan.Road;
import dev.villageroads.plan.Settings;
import dev.villageroads.terrain.PaperTerrainOracle;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import javax.imageio.ImageIO;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** {@code /roads map [radius]}: draws the planned network around the player, or around 0 0 from the console. */
final class RoadsCommand implements TabExecutor {

    private static final int DEFAULT_RADIUS = 2000;
    private static final int MAX_RADIUS = 5000;

    private final JavaPlugin plugin;
    private final RoadWorlds worlds;
    private final AtomicBoolean busy = new AtomicBoolean();

    RoadsCommand(JavaPlugin plugin, RoadWorlds worlds) {
        this.plugin = plugin;
        this.worlds = worlds;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length < 1 || args.length > 2 || !args[0].equals("map")) {
            return false;
        }
        int radius = DEFAULT_RADIUS;
        if (args.length == 2) {
            try {
                radius = Integer.parseInt(args[1]);
            } catch (NumberFormatException e) {
                return false;
            }
        }
        if (radius < 200 || radius > MAX_RADIUS) {
            sender.sendMessage("The radius must be between 200 and " + MAX_RADIUS + " blocks.");
            return true;
        }
        World world = sender instanceof Player player ? player.getWorld() : plugin.getServer().getWorlds().getFirst();
        int x = sender instanceof Player player ? player.getLocation().getBlockX() : 0;
        int z = sender instanceof Player player ? player.getLocation().getBlockZ() : 0;
        PaperTerrainOracle oracle;
        try {
            oracle = new PaperTerrainOracle(world);
        } catch (IllegalStateException e) {
            sender.sendMessage(e.getMessage());
            return true;
        }
        if (!busy.compareAndSet(false, true)) {
            sender.sendMessage("Another map is still being drawn.");
            return true;
        }
        sender.sendMessage("Planning roads within " + radius + " blocks of " + x + " " + z + ". This can take a minute.");
        int size = radius;
        Thread.ofPlatform().daemon().name("roads-map").start(() -> draw(sender, world, oracle, x, z, size));
        return true;
    }

    private void draw(CommandSender sender, World world, PaperTerrainOracle oracle, int x, int z, int radius) {
        String result;
        try (ExecutorService pool = Executors.newFixedThreadPool(
                Math.max(1, Runtime.getRuntime().availableProcessors() / 2), Thread.ofPlatform().daemon().name("roads-map-", 0).factory())) {
            NetworkPlanner planner = worlds.planner(world).orElseGet(() -> new NetworkPlanner(oracle, Settings.DEFAULT));
            List<Road> roads = RoadMap.plan(planner, x, z, radius, pool);
            Path file = plugin.getDataPath().resolve("maps").resolve(world.getName() + "_" + x + "_" + z + "_" + radius + ".png");
            Files.createDirectories(file.getParent());
            ImageIO.write(RoadMap.draw(oracle, planner, roads, x, z, radius, radius / 600.0, pool), "png", file.toFile());
            result = "Drew " + roads.size() + " roads: " + file;
        } catch (Exception e) {
            plugin.getSLF4JLogger().error("Could not draw the road map", e);
            result = "Could not draw the map; see the server log.";
        } finally {
            busy.set(false);
        }
        String message = result;
        if (plugin.isEnabled()) {
            plugin.getServer().getScheduler().runTask(plugin, () -> sender.sendMessage(message));
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return args.length == 1 ? List.of("map") : List.of();
    }
}
