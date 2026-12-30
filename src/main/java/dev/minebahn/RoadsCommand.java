package dev.minebahn;

import dev.minebahn.RoadWorlds.RoadWorld;
import dev.minebahn.map.RoadMap;
import dev.minebahn.plan.NetworkPlanner;
import dev.minebahn.plan.Road;
import dev.minebahn.plan.Road.Kind;
import dev.minebahn.plan.Road.Point;
import dev.minebahn.plan.Settings;
import dev.minebahn.plan.VillageGraph.Link;
import dev.minebahn.plan.VillageGraph.Node;
import dev.minebahn.terrain.PaperTerrainOracle;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import javax.imageio.ImageIO;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** The {@code /roads} command. It looks around the player, or around 0 0 of the first world from the console. */
final class RoadsCommand implements TabExecutor {

    private static final int DEFAULT_RADIUS = 2000;
    private static final int MAX_RADIUS = 5000;
    /** How far away {@code info} looks for roads and villages. */
    private static final int ROADS_WITHIN = 600;
    private static final int VILLAGES_WITHIN = 2500;
    private static final int VILLAGES = 3;
    private static final String[] DIRECTIONS = {"east", "south-east", "south", "south-west", "west", "north-west", "north", "north-east"};

    private final JavaPlugin plugin;
    private final RoadWorlds worlds;
    private final Settings forNewWorlds;
    /** Planning takes the server's processors, so there is one answer at a time. */
    private final AtomicBoolean busy = new AtomicBoolean();

    /** @param forNewWorlds used to draw maps of worlds without roads */
    RoadsCommand(JavaPlugin plugin, RoadWorlds worlds, Settings forNewWorlds) {
        this.plugin = plugin;
        this.worlds = worlds;
        this.forNewWorlds = forNewWorlds;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        Location at = sender instanceof Player player ? player.getLocation() : new Location(plugin.getServer().getWorlds().getFirst(), 0, 0, 0);
        World world = at.getWorld();
        int x = at.getBlockX(), z = at.getBlockZ();
        switch (args.length == 0 ? "" : args[0]) {
            case "info" -> {
                Optional<RoadWorld> roads = worlds.get(world);
                if (roads.isEmpty()) {
                    sender.sendMessage("This world has no roads: " + world.getName() + ".");
                } else {
                    answer(sender, () -> info(roads.get(), x, z));
                }
            }
            case "stats" -> stats(sender);
            case "map" -> {
                int radius = DEFAULT_RADIUS;
                if (args.length > 1) {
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
                PaperTerrainOracle oracle;
                try {
                    oracle = new PaperTerrainOracle(world);
                } catch (IllegalStateException e) {
                    sender.sendMessage(e.getMessage());
                    return true;
                }
                NetworkPlanner planner = worlds.get(world).map(RoadWorld::planner).orElseGet(() -> new NetworkPlanner(oracle, forNewWorlds));
                int size = radius;
                if (answer(sender, () -> List.of(map(world, oracle, planner, x, z, size)))) {
                    sender.sendMessage("Planning roads within " + radius + " blocks of " + x + " " + z + ". This can take a minute.");
                }
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    /** Works the answer out in the background. Returns false if that is not possible now. */
    private boolean answer(CommandSender sender, Callable<List<Component>> work) {
        if (!busy.compareAndSet(false, true)) {
            sender.sendMessage("Still working on the last request.");
            return false;
        }
        Thread.ofPlatform().daemon().name("roads-command").start(() -> {
            List<Component> lines;
            try {
                lines = work.call();
            } catch (Exception e) {
                plugin.getSLF4JLogger().error("The /roads command failed", e);
                lines = List.of(Component.text("That did not work; see the server log."));
            } finally {
                busy.set(false);
            }
            List<Component> out = lines;
            if (plugin.isEnabled()) {
                plugin.getServer().getScheduler().runTask(plugin, () -> out.forEach(sender::sendMessage));
            }
        });
        return true;
    }

    // ---- info -------------------------------------------------------------------------------------------

    private static List<Component> info(RoadWorld world, int x, int z) {
        NetworkPlanner planner = world.planner();
        List<Component> out = new ArrayList<>();
        Road nearest = null;
        Point point = null;
        for (Road road : planner.roadsNear(x - ROADS_WITHIN, z - ROADS_WITHIN, 2 * ROADS_WITHIN, 0)) {
            for (Point p : road.points()) {
                if ((p.kind() == Kind.ROAD || p.kind() == Kind.FORD) && distance(p.x(), p.z(), x, z) <= ROADS_WITHIN
                    && (point == null || distance(p.x(), p.z(), x, z) < distance(point.x(), point.z(), x, z))) {
                    nearest = road;
                    point = p;
                }
            }
        }
        if (nearest == null) {
            out.add(title("No road within " + ROADS_WITHIN + " blocks."));
        } else {
            out.add(title("Nearest road: ").append(place((int) Math.floor(point.x()), (int) point.y() + 1, (int) Math.floor(point.z())))
                .append(plain(", " + where(point.x(), point.z(), x, z))));
            out.add(plain("  " + describe(nearest)));
        }
        List<Node> villages = planner.villagesIn(x - VILLAGES_WITHIN, z - VILLAGES_WITHIN, x + VILLAGES_WITHIN, z + VILLAGES_WITHIN).stream()
            .sorted(Comparator.comparingDouble((Node n) -> distance(n.x(), n.z(), x, z))).limit(VILLAGES).toList();
        out.add(title(villages.isEmpty() ? "No village within " + VILLAGES_WITHIN + " blocks." : "Nearest villages:"));
        for (Node v : villages) {
            Component line = plain("  ").append(village(world, v)).append(plain(", " + where(v.x(), v.z(), x, z) + "; "));
            List<Node> linked = planner.links(v).stream().filter(l -> planner.road(l).isPresent()).map(l -> l.other(v)).toList();
            line = line.append(plain(linked.isEmpty() ? "no roads" : linked.size() == 1 ? "road to " : "roads to "));
            for (int i = 0; i < linked.size(); i++) {
                line = line.append(plain(i == 0 ? "" : i == linked.size() - 1 ? " and " : ", ")).append(village(world, linked.get(i)));
            }
            out.add(planner.dockRoad(v).isPresent() ? line.append(plain("; dock at the ocean")) : line);
        }
        return out;
    }

    private static String describe(Road road) {
        Link link = road.link();
        String what = link == null ? "From the village at " + road.village().x() + " " + road.village().z() + " to its dock"
            : "Between the villages at " + link.a().x() + " " + link.a().z() + " and " + link.b().x() + " " + link.b().z();
        StringBuilder out = new StringBuilder(what + ": " + (long) (road.points().size() * 4) + " blocks");
        for (Kind kind : Kind.values()) {
            long count = road.sections().stream().filter(s -> s.kind() == kind).count();
            String name = switch (kind) {
                case ROAD -> null;
                case FORD -> "ford";
                case FERRY -> "ferry crossing";
                case ICE -> "crossing over ice";
                case GAP -> "stretch without road";
            };
            if (count > 0 && name != null) {
                out.append(", ").append(count).append(' ')
                    .append(count == 1 ? name : kind == Kind.ICE ? "crossings over ice" : kind == Kind.GAP ? "stretches without road" : name + "s");
            }
        }
        return out.append('.').toString();
    }

    private static Component village(RoadWorld world, Node village) {
        return place(village.x(), world.oracle().column(village.x(), village.z()).surfaceY() + 1, village.z());
    }

    /** Coordinates that fill in a teleport command when clicked. */
    private static Component place(int x, int y, int z) {
        return Component.text(x + " " + z, NamedTextColor.AQUA).clickEvent(ClickEvent.suggestCommand("/tp @s " + x + " " + y + " " + z));
    }

    private static Component title(String text) {
        return Component.text(text, NamedTextColor.GOLD);
    }

    private static Component plain(String text) {
        return Component.text(text, NamedTextColor.WHITE);
    }

    private static double distance(double x, double z, double toX, double toZ) {
        return Math.hypot(x - toX, z - toZ);
    }

    private static String where(double x, double z, int fromX, int fromZ) {
        long blocks = Math.round(distance(x, z, fromX, fromZ));
        int eighth = Math.floorMod(Math.round(Math.atan2(z - fromZ, x - fromX) / (Math.PI / 4)), 8);
        return blocks < 5 ? "right here" : blocks + " blocks " + DIRECTIONS[eighth];
    }

    // ---- stats ------------------------------------------------------------------------------------------

    private void stats(CommandSender sender) {
        if (worlds.all().isEmpty()) {
            sender.sendMessage("No world has roads.");
        }
        worlds.all().forEach((name, world) -> {
            var planned = world.planner().stats();
            var stored = world.store().stats();
            var waited = world.index().stats();
            sender.sendMessage(title("Roads in " + name + " since the server started"));
            sender.sendMessage(plain(String.format(Locale.ROOT, "  Planned: %d roads, %.2f s each, %.1f s at most", planned.roads(),
                planned.total() / Math.max(1, planned.roads()), planned.longest())));
            sender.sendMessage(plain(String.format(Locale.ROOT, "  Stored: %d routes, %.1f MB; %d plans read back", stored.routes(), stored.bytes() / 1e6, stored.loaded())));
            sender.sendMessage(plain(String.format(Locale.ROOT, "  Chunk generation waited for a plan %d times, %.1f s in total, %.1f s at most",
                waited.waits(), waited.total(), waited.longest())));
        });
    }

    // ---- map --------------------------------------------------------------------------------------------

    private Component map(World world, PaperTerrainOracle oracle, NetworkPlanner planner, int x, int z, int radius) throws Exception {
        try (ExecutorService pool = Executors.newFixedThreadPool(
                Math.max(1, Runtime.getRuntime().availableProcessors() / 2), Thread.ofPlatform().daemon().name("roads-map-", 0).factory())) {
            List<Road> roads = RoadMap.plan(planner, x, z, radius, pool);
            Path file = plugin.getDataPath().resolve("maps").resolve(world.getName() + "_" + x + "_" + z + "_" + radius + ".png");
            Files.createDirectories(file.getParent());
            ImageIO.write(RoadMap.draw(oracle, planner, roads, x, z, radius, radius / 600.0, pool), "png", file.toFile());
            return plain("Drew " + roads.size() + " roads: " + file);
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return switch (args.length) {
            case 1 -> List.of("info", "map", "stats").stream().filter(s -> s.startsWith(args[0])).toList();
            case 2 -> args[0].equals("map") ? List.of("1000", "2000", "5000") : List.of();
            default -> List.of();
        };
    }
}
