package dev.minebahn.probe;

import dev.minebahn.map.RoadMap;
import dev.minebahn.plan.NetworkPlanner;
import dev.minebahn.plan.Road;
import dev.minebahn.plan.Settings;
import dev.minebahn.terrain.PaperTerrainOracle;
import dev.minebahn.terrain.TerrainOracle.Cell;
import dev.minebahn.terrain.TerrainOracle.Column;
import dev.minebahn.terrain.TerrainOracle.Pos;
import dev.minebahn.terrain.TerrainOracle.Village;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.WorldInitEvent;
import org.bukkit.generator.BlockPopulator;
import org.bukkit.generator.LimitedRegion;
import org.bukkit.generator.WorldInfo;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * Compares predictions and plans with what the server really generates.
 * Started with {@code -Dminebahn.probe=} and one or more parts, see {@link #run}; stops the server when done.
 */
public final class FeasibilityProbe implements Listener {

    private final JavaPlugin plugin;
    private final Set<String> parts;
    private World world;
    private PaperTerrainOracle oracle;
    private final ExecutorService pool = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "roads-planner");
        t.setDaemon(true);
        return t;
    });

    public FeasibilityProbe(JavaPlugin plugin, String parts) {
        this.plugin = plugin;
        this.parts = Set.of(parts.split(","));
    }

    public void start(World world) {
        this.world = world;
        this.oracle = new PaperTerrainOracle(world);
        Thread thread = new Thread(this::run, "roads-probe");
        thread.setDaemon(true);
        thread.start();
    }

    private void run() {
        say("START seed=%d version=%s parts=%s", world.getSeed(), plugin.getServer().getMinecraftVersion(), parts);
        part("timing", this::timing);
        part("villages", this::villages);
        part("terrain", this::terrain);
        part("network", this::network);
        part("populator", this::populator);
        part("columns", this::columns);
        part("half", this::half);
        part("crash", () -> {
            half();
            Runtime.getRuntime().halt(1);
        });
        part("roads", this::roads);
        part("pregen", this::pregenerate);
        part("tour", () -> new Tour(world, oracle, pool, this::say).run(Integer.getInteger("minebahn.map", 1500)));
        say("DONE");
        plugin.getServer().getScheduler().runTask(plugin, () -> plugin.getServer().shutdown());
    }

    private interface Part {
        void run() throws Exception;
    }

    interface Say {
        void say(String format, Object... args);
    }

    private void part(String name, Part part) {
        if (!parts.contains(name)) {
            return;
        }
        long t = System.nanoTime();
        try {
            part.run();
            say("%s finished in %.1f s", name, (System.nanoTime() - t) / 1e9);
        } catch (Throwable e) {
            plugin.getSLF4JLogger().error("PROBE {} FAILED", name, e);
        }
    }

    private void say(String format, Object... args) {
        plugin.getSLF4JLogger().info("PROBE {}", String.format(format, args));
    }

    private <T> T onMain(Callable<T> task) throws Exception {
        return plugin.getServer().getScheduler().callSyncMethod(plugin, task).get();
    }

    // ---- speed of single lookups -------------------------------------------------------------

    private void timing() throws Exception {
        Random random = new Random(1);
        for (int i = 0; i < 3000; i++) oracle.column(random.nextInt(20000), random.nextInt(20000)); // warm up
        for (int threads : new int[]{1, 4}) {
            int each = 4000;
            long t = System.nanoTime();
            List<Future<?>> all = new ArrayList<>();
            for (int k = 0; k < threads; k++) {
                int offset = 30000 * (k + 1);
                all.add(pool.submit(() -> {
                    for (int i = 0; i < each; i++) oracle.column(offset + (i % 200) * 8, (i / 200) * 8);
                }));
            }
            for (Future<?> f : all) f.get();
            double us = (System.nanoTime() - t) / 1000.0;
            say("timing column threads=%d: %.0f us each per thread, %.0f columns/s in total", threads, us / each, threads * each / (us / 1e6));
        }
        long t = System.nanoTime();
        for (int i = 0; i < 20000; i++) oracle.biome((i % 200) * 16 - 40000, 70, (i / 200) * 16);
        say("timing biome: %.1f us each", (System.nanoTime() - t) / 1000.0 / 20000);
        int found = 0;
        t = System.nanoTime();
        for (int i = 0; i < 100; i++) if (oracle.village(new Cell(200 + i % 10, 200 + i / 10)).isPresent()) found++;
        long light = System.nanoTime();
        int lightFound = 0;
        for (int i = 0; i < 1600; i++) if (oracle.hasVillage(new Cell(400 + i % 40, 400 + i / 40))) lightFound++;
        say("timing light village check: %.0f us per cell (%d of 1600)", (System.nanoTime() - light) / 1000.0 / 1600, lightFound);
        t += System.nanoTime() - light;
        say("timing village check: %.0f us per cell (%d of 100 have a village)", (System.nanoTime() - t) / 1000.0 / 100, found);
    }

    // ---- are predicted villages real, and are the layouts identical? --------------------------

    private void villages() throws Exception {
        int r = Integer.getInteger("minebahn.radius", 10);
        ServerLevel level = ((CraftWorld) world).getHandle();
        var registry = level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.STRUCTURE);
        List<Cell> cells = new ArrayList<>();
        for (int cx = -r; cx < r; cx++) for (int cz = -r; cz < r; cz++) cells.add(new Cell(cx, cz));
        Map<Cell, Future<Optional<Village>>> predictions = new HashMap<>();
        Map<Cell, Future<Boolean>> light = new HashMap<>();
        for (Cell c : cells) {
            predictions.put(c, pool.submit(() -> oracle.village(c)));
            light.put(c, pool.submit(() -> oracle.hasVillage(c)));
        }
        Map<Cell, Optional<Village>> actual = new HashMap<>();
        for (int from = 0; from < cells.size(); from += 40) {
            List<Cell> batch = cells.subList(from, Math.min(cells.size(), from + 40));
            onMain(() -> {
                for (Cell c : batch) {
                    Pos p = oracle.candidate(c);
                    actual.put(c, level.getChunkSource().getChunk(p.x() >> 4, p.z() >> 4, ChunkStatus.STRUCTURE_STARTS, true)
                        .getAllStarts().entrySet().stream()
                        .filter(e -> e.getValue().isValid() && registry.wrapAsHolder(e.getKey()).is(StructureTags.VILLAGE))
                        .map(e -> oracle.describe(registry.getKey(e.getKey()).toString(), e.getValue())).findFirst());
                }
                return null;
            });
        }
        Map<String, Integer> differs = new TreeMap<>();
        int right = 0, lightRight = 0, same = 0, villages = 0;
        for (Cell c : cells) {
            Optional<Village> real = actual.get(c), predicted = predictions.get(c).get();
            if (predicted.isPresent() == real.isPresent()) right++;
            if (light.get(c).get() == real.isPresent()) lightRight++;
            if (real.isPresent()) {
                villages++;
                if (real.equals(predicted)) {
                    same++;
                } else if (predicted.isPresent()) {
                    Village a = predicted.get(), b = real.get();
                    if (!a.type().equals(b.type())) differs.merge("type", 1, Integer::sum);
                    if (!a.bounds().equals(b.bounds())) differs.merge("bounds", 1, Integer::sum);
                    if (!a.pieces().equals(b.pieces())) differs.merge("piece order or shape", 1, Integer::sum);
                    if (!Set.copyOf(a.pieces()).equals(Set.copyOf(b.pieces()))) differs.merge("piece shape", 1, Integer::sum);
                    if (!Set.copyOf(a.streetEnds()).equals(Set.copyOf(b.streetEnds()))) differs.merge("street ends", 1, Integer::sum);
                    if (!oracle.village(c).equals(predicted)) differs.merge("prediction itself changed", 1, Integer::sum);
                }
            }
        }
        say("villages: %d cells, full check right in %d, light check right in %d; %d villages, %d with identical layout; differences %s",
            cells.size(), right, lightRight, villages, same, differs);
    }

    // ---- predicted ground, water and biome against generated chunks ---------------------------

    private void terrain() throws Exception {
        Map<String, List<int[]>> sites = new TreeMap<>();
        for (int ring = 4; ring < 60; ring++) {
            for (int i = -ring; i < ring; i++) {
                for (int[] q : new int[][]{{i, -ring}, {ring, i}, {-i, ring}, {-ring, -i}}) {
                    int x = q[0] * 96, z = q[1] * 96;
                    String biome = oracle.biome(x, 63, z).replace("minecraft:", "");
                    String kind = kind(biome);
                    List<int[]> list = sites.computeIfAbsent(kind, k -> new ArrayList<>());
                    if (list.size() < 4 && list.stream().allMatch(o -> Math.hypot(o[0] - x, o[1] - z) > 400)) {
                        list.add(new int[]{x, z});
                    }
                }
            }
        }
        for (var site : sites.entrySet()) {
            List<CompletableFuture<ChunkSnapshot>> chunks = new ArrayList<>();
            for (int[] at : site.getValue()) {
                for (int dx = -2; dx <= 2; dx++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        chunks.add(world.getChunkAtAsync((at[0] >> 4) + dx, (at[1] >> 4) + dz, true)
                            .thenApply(c -> c.getChunkSnapshot(true, true, false)));
                    }
                }
            }
            List<Integer> errors = new ArrayList<>();
            int waterRight = 0, falseWater = 0, missedWater = 0, biomeRight = 0, n = 0;
            for (var future : chunks) {
                ChunkSnapshot c = future.get(120, TimeUnit.SECONDS);
                for (int x = 2; x < 16; x += 4) {
                    for (int z = 2; z < 16; z += 4) {
                        int bx = c.getX() * 16 + x, bz = c.getZ() * 16 + z;
                        Column p = oracle.column(bx, bz);
                        int y = c.getHighestBlockYAt(x, z);
                        boolean water = false;
                        while (y > world.getMinHeight() && !ground(c.getBlockType(x, y, z))) {
                            Material m = c.getBlockType(x, y, z);
                            water |= m == Material.WATER || m == Material.ICE || Tag.ICE.isTagged(m) || m == Material.LAVA;
                            y--;
                        }
                        n++;
                        errors.add(y - p.groundY());
                        if (water == p.water()) waterRight++; else if (p.water()) falseWater++; else missedWater++;
                        if (c.getBiome(x, Math.max(y, 60), z).getKey().toString().equals(oracle.biome(bx, Math.max(y, 60), bz))) biomeRight++;
                    }
                }
            }
            if (n == 0) continue;
            int[] abs = errors.stream().mapToInt(Math::abs).sorted().toArray();
            int[] signed = errors.stream().mapToInt(i -> i).sorted().toArray();
            say("terrain %-9s n=%-5d ground: exact %.0f%%, within1 %.1f%%, within3 %.1f%%, p99 off by %d, worst %d..%d | water right %.1f%% (false %d, missed %d) | biome right %.2f%%",
                site.getKey(), n, pct(Arrays.stream(abs).filter(i -> i == 0).count(), n), pct(Arrays.stream(abs).filter(i -> i <= 1).count(), n),
                pct(Arrays.stream(abs).filter(i -> i <= 3).count(), n), abs[(int) (abs.length * .99)], signed[0], signed[n - 1],
                pct(waterRight, n), falseWater, missedWater, pct(biomeRight, n));
        }
    }

    private static double pct(long part, long all) {
        return 100.0 * part / all;
    }

    private static String kind(String b) {
        if (b.contains("jungle")) return "jungle";
        if (b.contains("swamp")) return "swamp";
        if (b.contains("river")) return "river";
        if (b.contains("beach") || b.contains("shore")) return "shore";
        if (b.contains("ocean")) return "ocean";
        if (b.contains("desert") || b.contains("badlands")) return "desert";
        if (b.contains("peak") || b.contains("slope") || b.contains("windswept") || b.contains("grove")) return "mountain";
        if (b.contains("forest") || b.contains("taiga")) return "forest";
        return "open";
    }

    static boolean ground(Material m) {
        String n = m.name();
        return m.isSolid() && !Tag.LOGS.isTagged(m) && !Tag.LEAVES.isTagged(m) && !Tag.ICE.isTagged(m)
            && !n.contains("MUSHROOM") && !n.contains("BAMBOO") && !n.contains("MANGROVE_ROOTS") && !n.contains("CACTUS")
            && !n.contains("PUMPKIN") && !n.contains("MELON") && !n.contains("BEE_NEST") && !n.contains("COCOA");
    }

    // ---- the real planner: checks on every road, and a map image ---------------------------------

    private void network() throws Exception {
        int radius = Integer.getInteger("minebahn.map", 3000);
        NetworkPlanner planner = new NetworkPlanner(oracle, Settings.DEFAULT);
        long t = System.nanoTime();
        List<Road> roads = RoadMap.plan(planner, 0, 0, radius, pool);
        double planning = (System.nanoTime() - t) / 1e9;
        RoadMap.check(planner, roads).forEach(line -> say("network: %s", line));
        dev.minebahn.map.RoadQuality.report(oracle, planner, roads).forEach(line -> say("network: %s", line));
        say("network: %d roads planned in %.1f s on 4 threads", roads.size(), planning);
        java.nio.file.Path file = plugin.getDataPath().resolve("maps/map.png");
        java.nio.file.Files.createDirectories(file.getParent());
        javax.imageio.ImageIO.write(RoadMap.draw(oracle, planner, roads, 0, 0, radius, radius / 600.0, pool), "png", file.toFile());
        say("network: map written to %s", file);
    }

    // ---- is the fast height lookup exactly right? -------------------------------------------------

    private void columns() throws Exception {
        int n = 24000;
        AtomicInteger wrong = new AtomicInteger();
        AtomicLong fast = new AtomicLong(), slow = new AtomicLong();
        List<Future<?>> jobs = new ArrayList<>();
        for (int k = 0; k < 4; k++) {
            int part = k;
            jobs.add(pool.submit(() -> {
                Random random = new Random(part);
                for (int i = 0; i < n / 4; i++) {
                    int x = random.nextInt(60000) - 30000, z = random.nextInt(60000) - 30000;
                    long t0 = System.nanoTime();
                    Column a = oracle.column(x, z);
                    long t1 = System.nanoTime();
                    Column b = oracle.wholeColumn(x, z);
                    if (i > 1000) { fast.addAndGet(t1 - t0); slow.addAndGet(System.nanoTime() - t1); }
                    if (!a.equals(b) && wrong.incrementAndGet() <= 5) say("columns: at %d %d fast %s, whole %s", x, z, a, b);
                }
            }));
        }
        for (Future<?> job : jobs) job.get();
        say("columns: %d compared, %d different; fast lookup takes %.0f%% of the time", n, wrong.get(), 100.0 * fast.get() / slow.get());
    }

    // ---- the same land with and without roads --------------------------------------------------------

    /** Generates about half of the area of a site and returns in the middle of the work. After a restart, the "roads" part does the rest. */
    private void half() throws Exception {
        int size = Integer.getInteger("minebahn.size", 24);
        NetworkPlanner planner = new NetworkPlanner(oracle, Settings.DEFAULT);
        World reverse = onMain(() -> new WorldCreator("probe_reverse").seed(world.getSeed()).createWorld());
        AtomicInteger done = new AtomicInteger();
        int all = 0;
        for (String site : System.getProperty("minebahn.site", "links").split(",")) {
            int[] middle = site(planner, site);
            int x0 = (middle[0] >> 4) - size / 2, z0 = (middle[1] >> 4) - size / 2;
            for (int x = 0; x < size; x++) for (int z = 0; z < size; z++) {
                all++;
                reverse.getChunkAtAsync(x0 + x, z0 + z, true).thenRun(done::incrementAndGet);
            }
        }
        while (done.get() < all / 2) Thread.sleep(5);
        say("half: stopping with %d of %d chunks finished", done.get(), all);
    }

    // ---- a large area at once, as a tool for pregeneration does -------------------------------------

    /** Generates the same squares with and without roads in turn. Asks for a limited number of chunks at a time. */
    private void pregenerate() throws Exception {
        int size = Integer.getInteger("minebahn.size", 24);
        World without = onMain(() -> new WorldCreator("probe_without").seed(world.getSeed()).createWorld());
        World with = onMain(() -> new WorldCreator("probe_with").seed(world.getSeed()).createWorld());
        pregenerate(without, 3000, 3000, 20); // warm up
        pregenerate(with, 3000, 3000, 20);
        double plain = 0, roads = 0;
        int number = 0;
        for (String site : System.getProperty("minebahn.site", "0/0").split(",")) {
            String[] at = site.split("/");
            int x0 = Integer.parseInt(at[0]) >> 4, z0 = Integer.parseInt(at[1]) >> 4;
            boolean roadsFirst = number++ % 2 == 1;
            double a = roadsFirst ? pregenerate(with, x0, z0, size) : pregenerate(without, x0, z0, size);
            double b = roadsFirst ? pregenerate(without, x0, z0, size) : pregenerate(with, x0, z0, size);
            plain += roadsFirst ? b : a;
            roads += roadsFirst ? a : b;
            System.gc();
            long memory = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) >> 20;
            say("pregen: %s, %d chunks: %.1f s without roads, %.1f s with; %d MB of memory in use", site, size * size, roadsFirst ? b : a, roadsFirst ? a : b, memory);
        }
        say("pregen: in total %.1f s without roads, %.1f s with, %.1f%% more", plain, roads, 100 * (roads / plain - 1));
        onMain(() -> plugin.getServer().dispatchCommand(plugin.getServer().getConsoleSender(), "roads stats"));
        Thread.sleep(200);
    }

    private double pregenerate(World target, int x0, int z0, int size) throws Exception {
        var room = new java.util.concurrent.Semaphore(100);
        AtomicLong slowest = new AtomicLong(), last = new AtomicLong();
        var watch = plugin.getServer().getScheduler().runTaskTimer(plugin, () -> {
            long now = System.nanoTime(), before = last.getAndSet(now);
            if (before != 0) slowest.accumulateAndGet(now - before, Math::max);
        }, 1, 1);
        long t = System.nanoTime();
        List<CompletableFuture<?>> all = new ArrayList<>();
        for (int x = 0; x < size; x++) for (int z = 0; z < size; z++) {
            room.acquire();
            all.add(target.getChunkAtAsync(x0 + x, z0 + z, true).whenComplete((chunk, e) -> room.release()));
        }
        CompletableFuture.allOf(all.toArray(CompletableFuture[]::new)).get(240, TimeUnit.SECONDS);
        double time = (System.nanoTime() - t) / 1e9;
        watch.cancel();
        say("pregen: %s %d chunks in %.1f s; longest time between two ticks %d ms", target.getName(), size * size, time, slowest.get() / 1_000_000);
        return time;
    }

    /** Checks one or more places, separated by commas. They share their worlds, which take longest to start. */
    private void roads() throws Exception {
        int size = Integer.getInteger("minebahn.size", 24);
        NetworkPlanner planner = new NetworkPlanner(oracle, Settings.DEFAULT);
        World without = onMain(() -> new WorldCreator("probe_without").seed(world.getSeed()).createWorld());
        World with = onMain(() -> new WorldCreator("probe_with").seed(world.getSeed()).createWorld());
        World reverse = onMain(() -> new WorldCreator("probe_reverse").seed(world.getSeed()).createWorld());
        if (size >= 24) generate(without, 3000, 3000, 14);  // warm up, only matters for timing
        int number = 0;
        for (String site : System.getProperty("minebahn.site", "links").split(",")) {
            try {
                roads(planner, site, ++number, size, without, with, reverse);
            } catch (RuntimeException e) {
                say("roads: site %s: %s", site, e);
            }
        }
    }

    private void roads(NetworkPlanner planner, String site, int number, int size, World without, World with, World reverse) throws Exception {
        int[] middle = site(planner, site);
        int x0 = (middle[0] >> 4) - size / 2, z0 = (middle[1] >> 4) - size / 2;
        List<Road> near = planner.roadsNear(x0 * 16, z0 * 16, size * 16, 16);
        say("roads: site %d %s at %d %d, %d roads nearby", number, site, middle[0], middle[1], near.size());
        // Small runs only check blocks, so the first two worlds can generate at the same time.
        Future<Double> early = size >= 24 ? null : pool.submit(() -> generate(without, x0, z0, size));
        double a = early == null ? generate(without, x0, z0, size) : 0, b = generate(with, x0, z0, size);
        if (early != null) a = early.get();
        long t = System.nanoTime();
        List<CompletableFuture<?>> all = new ArrayList<>();
        for (int x = size - 1; x >= 0; x--) for (int z = size - 1; z >= 0; z--) all.add(reverse.getChunkAtAsync(x0 + x, z0 + z, true));
        CompletableFuture.allOf(all.toArray(CompletableFuture[]::new)).get(240, TimeUnit.SECONDS);
        say("roads: %d chunks; without roads %.1f s, with roads and nothing planned yet %.1f s, in reverse order %.1f s",
            size * size, a, b, (System.nanoTime() - t) / 1e9);

        Blocks plain = new Blocks(snapshots(without, x0, z0, size), x0, z0, size);
        Blocks road = new Blocks(snapshots(with, x0, z0, size), x0, z0, size);
        Blocks back = new Blocks(snapshots(reverse, x0, z0, size), x0, z0, size);
        new RoadCheck(oracle, planner, near, plain, road, back, this::say).run();

        java.nio.file.Path maps = plugin.getDataPath().resolve("maps");
        java.nio.file.Files.createDirectories(maps);
        int half = Math.min(40, size * 8 - 16);
        javax.imageio.ImageIO.write(road.fromAbove(3), "png", maps.resolve(number + "-real.png").toFile());
        javax.imageio.ImageIO.write(road.fromTheSide(middle[0] - half, middle[1] - half, 2 * half, 6), "png", maps.resolve(number + "-side.png").toFile());
        int shown = 0;
        for (Road r : near) for (var marker : r.markers()) {
            if (shown == 3 || !road.contains(marker.x(), marker.z(), 24)) continue;
            var lamp = MarkerCheck.lamp(road, marker);
            if (lamp != null) javax.imageio.ImageIO.write(road.closeUp(lamp.x(), lamp.y(), lamp.z(), 6, 20), "png", maps.resolve(number + "-marker" + ++shown + ".png").toFile());
        }
        javax.imageio.ImageIO.write(plain.fromTheSide(middle[0] - half, middle[1] - half, 2 * half, 6), "png", maps.resolve(number + "-before.png").toFile());
    }

    /** A place to look at: the village with most links, the steepest piece of road, a village type, the edge of a jungle or swamp, or a road in a biome with this in its name. */
    private int[] site(NetworkPlanner planner, String site) throws Exception {
        if (site.contains("/")) return java.util.Arrays.stream(site.split("/")).mapToInt(Integer::parseInt).toArray();
        if (site.equals("links")) {
            var v = planner.villagesIn(-3000, -3000, 3000, 3000).stream()
                .max(java.util.Comparator.comparingInt((dev.minebahn.plan.VillageGraph.Node n) -> planner.links(n).size()).thenComparing(n -> n)).orElseThrow();
            return new int[]{v.x(), v.z()};
        }
        if (site.startsWith("village_")) {
            for (var v : planner.villagesIn(-8000, -8000, 8000, 8000).stream().sorted(java.util.Comparator.comparingLong(n -> (long) n.x() * n.x() + (long) n.z() * n.z())).toList()) {
                if (!planner.layout(v).type().contains(site)) continue;
                for (var link : planner.links(v)) {
                    Optional<Road> road = planner.road(link);
                    if (road.isEmpty() || road.get().points().size() < 40) continue;
                    List<Road.Point> points = road.get().points();
                    Road.Point p = points.get(link.a().equals(v) ? 18 : points.size() - 19);
                    if (p.kind() == Road.Kind.ROAD) return new int[]{(int) p.x(), (int) p.z()};
                }
            }
            throw new IllegalStateException("No road at a " + site);
        }
        Road.Point best = null;
        double most = -1;
        List<Road> planned = RoadMap.plan(planner, 0, 0, Integer.getInteger("minebahn.map", 3000), pool);
        if (site.startsWith("ford") || site.startsWith("ferry") || site.startsWith("dock")) {
            // A number after the name picks another one, such as ford2 for the third widest ford.
            int skip = Integer.parseInt("0" + site.replaceAll("[a-z]", ""));
            if (site.startsWith("ford")) {
                record Ford(Road.Point middle, int points) {}
                return planned.stream().flatMap(r -> r.sections().stream().filter(s -> s.kind() == Road.Kind.FORD)
                        .map(s -> new Ford(r.points().get((s.from() + s.to()) / 2), s.to() - s.from() + 1)))
                    .sorted(java.util.Comparator.comparingInt((Ford f) -> -f.points).thenComparing(f -> f.middle.x())).skip(skip)
                    .map(f -> new int[]{(int) f.middle.x(), (int) f.middle.z()}).findFirst().orElseThrow();
            }
            return planned.stream().filter(r -> (r.link() == null) == site.startsWith("dock")).flatMap(r -> r.docks().stream()).skip(skip)
                .map(d -> new int[]{(int) d.x(), (int) d.z()}).findFirst().orElseThrow();
        }
        if (site.startsWith("mark_")) {
            // Such as mark_swamp1: the marker halfway through the second longest row of markers in a biome with this in its name.
            int skip = Integer.parseInt("0" + site.replaceAll("[^0-9]", ""));
            String biome = site.substring(5).replaceAll("[0-9]", "");
            return planned.stream().map(r -> r.markers().stream().filter(m -> m.biome().contains(biome)).toList()).filter(l -> !l.isEmpty())
                .sorted(java.util.Comparator.comparingInt((List<dev.minebahn.plan.Marker> l) -> -l.size()).thenComparing(l -> l.getFirst().x())).skip(skip)
                .map(l -> l.get(l.size() / 2)).map(m -> new int[]{m.x(), m.z()}).findFirst().orElseThrow(() -> new IllegalStateException("No such marker"));
        }
        for (Road road : planned) {
            List<Road.Point> points = road.points();
            for (int i = 10; i < points.size() - 10; i++) {
                Road.Point p = points.get(i);
                if (site.equals("gap") && p.kind() == Road.Kind.ROAD && points.get(i + 1).kind() == Road.Kind.GAP) return new int[]{(int) p.x(), (int) p.z()};
                if (points.subList(i - 8, i + 9).stream().anyMatch(q -> q.kind() != Road.Kind.ROAD)) continue;
                double work = 0;
                for (int k = i - 5; k <= i + 5; k++) work += Math.min(8, Math.abs(points.get(k).y() - points.get(k).ground()));
                if (work > most && (site.equals("steep") || oracle.biome((int) p.x(), p.ground(), (int) p.z()).contains(site))) {
                    most = work;
                    best = p;
                }
            }
        }
        if (best == null) throw new IllegalStateException("No road in " + site);
        return new int[]{(int) best.x(), (int) best.z()};
    }

    private static List<CompletableFuture<ChunkSnapshot>> snapshots(World w, int x0, int z0, int size) {
        List<CompletableFuture<ChunkSnapshot>> out = new ArrayList<>();
        for (int x = 0; x < size; x++) for (int z = 0; z < size; z++) {
            out.add(w.getChunkAtAsync(x0 + x, z0 + z, true).thenApply(c -> c.getChunkSnapshot(true, true, false)));
        }
        return out;
    }

    // ---- waiting for a plan inside chunk generation, and roads through forests ------------------

    private final Map<Long, CompletableFuture<Integer>> plans = new ConcurrentHashMap<>();
    private final AtomicLong waited = new AtomicLong();
    private final AtomicInteger waits = new AtomicInteger();

    @EventHandler
    public void onInit(WorldInitEvent event) {
        if (event.getWorld().getName().equals("probe_roads")) {
            event.getWorld().getPopulators().add(new TestRoad());
        }
    }

    private void populator() throws Exception {
        World plain = onMain(() -> new WorldCreator("probe_plain").seed(world.getSeed()).createWorld());
        World roads = onMain(() -> new WorldCreator("probe_roads").seed(world.getSeed()).createWorld());
        int[] forest = forest();
        int size = 24;
        generate(plain, 0, 0, 12); // warm up
        generate(roads, 1000, 1000, 6);
        double a = generate(plain, forest[0], forest[1], size);
        waits.set(0);
        waited.set(0);
        double b = generate(roads, forest[0], forest[1], size);
        say("populator: %d chunks; plain %.1f s, with cold planning and waiting %.1f s; %d plans, chunk threads waited %.1f s in total",
            size * size, a, b, plans.size(), waited.get() / 1e9);

        int columns = 0, blocked = 0, floating = 0, missing = 0;
        Map<String, Integer> what = new HashMap<>();
        for (int cx = 1; cx < size - 1; cx++) {
            for (int cz = 1; cz < size - 1; cz++) {
                ChunkSnapshot c = roads.getChunkAtAsync(forest[0] + cx, forest[1] + cz).get(60, TimeUnit.SECONDS).getChunkSnapshot(true, false, false);
                for (int z = 0; z < 16; z++) {
                    for (int x = 7; x <= 9; x++) {
                        int y = roads.getMaxHeight() - 1;
                        while (y > roads.getMinHeight() && c.getBlockType(x, y, z) != Material.DIRT_PATH) y--;
                        columns++;
                        if (y == roads.getMinHeight()) { missing++; continue; }
                        for (int h = 1; h <= 4; h++) {
                            Material m = c.getBlockType(x, y + h, z);
                            if (!m.isAir()) { blocked++; what.merge(m.name(), 1, Integer::sum); break; }
                        }
                        for (int h = 5; h <= 20 && y + h < roads.getMaxHeight(); h++) {
                            if (Tag.LOGS.isTagged(c.getBlockType(x, y + h, z)) && c.getBlockType(x, y + h - 1, z).isAir()) { floating++; break; }
                        }
                    }
                }
            }
        }
        say("populator: %d road columns; %d with something in the headroom %s, %d under a cut-off tree trunk, %d not placed", columns, blocked, what, floating, missing);
    }

    private int[] forest() {
        for (int ring = 5; ring < 200; ring++) {
            for (int i = -ring; i < ring; i++) {
                int x = i * 128, z = ring * 128;
                boolean all = true;
                for (int k = 0; k <= 3 && all; k++) all = kind(oracle.biome(x + k * 128, 70, z + k * 128).replace("minecraft:", "")).equals("forest");
                if (all) return new int[]{x >> 4, z >> 4};
            }
        }
        return new int[]{40, 40};
    }

    private double generate(World target, int x0, int z0, int size) throws Exception {
        long t = System.nanoTime();
        List<CompletableFuture<?>> all = new ArrayList<>();
        for (int x = 0; x < size; x++) for (int z = 0; z < size; z++) all.add(target.getChunkAtAsync(x0 + x, z0 + z, true));
        CompletableFuture.allOf(all.toArray(CompletableFuture[]::new)).get(240, TimeUnit.SECONDS);
        return (System.nanoTime() - t) / 1e9;
    }

    /** A straight road along z in every chunk. Each 8x8 chunk region first waits for a plan of realistic size. */
    private final class TestRoad extends BlockPopulator {
        @Override
        public void populate(WorldInfo info, Random random, int chunkX, int chunkZ, LimitedRegion region) {
            int rx = chunkX >> 3, rz = chunkZ >> 3;
            CompletableFuture<Integer> plan = plans.computeIfAbsent(((long) rx << 32) | (rz & 0xffffffffL),
                k -> CompletableFuture.supplyAsync(() -> {
                    int sum = 0;
                    for (int i = 0; i < 2000; i++) sum += oracle.column(rx * 128 + (i % 50) * 16, rz * 128 + (i / 50) * 16).groundY();
                    return sum;
                }, pool));
            if (!plan.isDone()) {
                long t = System.nanoTime();
                plan.join();
                waited.addAndGet(System.nanoTime() - t);
                waits.incrementAndGet();
            }
            for (int z = 0; z < 16; z++) {
                for (int x = 7; x <= 9; x++) {
                    int bx = chunkX * 16 + x, bz = chunkZ * 16 + z;
                    int y = region.getHighestBlockYAt(bx, bz);
                    while (y > info.getMinHeight() && !ground(region.getType(bx, y, bz))) y--;
                    region.setType(bx, y, bz, Material.DIRT_PATH);
                    for (int h = 1; h <= 24 && y + h < info.getMaxHeight(); h++) {
                        Material m = region.getType(bx, y + h, bz);
                        if (h <= 4 || Tag.LOGS.isTagged(m)) region.setType(bx, y + h, bz, Material.AIR);
                    }
                }
            }
        }
    }
}
