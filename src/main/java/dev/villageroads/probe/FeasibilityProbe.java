package dev.villageroads.probe;

import dev.villageroads.map.RoadMap;
import dev.villageroads.plan.NetworkPlanner;
import dev.villageroads.plan.Road;
import dev.villageroads.plan.Settings;
import dev.villageroads.terrain.PaperTerrainOracle;
import dev.villageroads.terrain.TerrainOracle.Cell;
import dev.villageroads.terrain.TerrainOracle.Column;
import dev.villageroads.terrain.TerrainOracle.Pos;
import dev.villageroads.terrain.TerrainOracle.Village;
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
 * Milestone 1 feasibility test. Compares predictions with what the server really generates.
 * Started with {@code -Dvillageroads.probe=villages,terrain,network,timing,populator}; stops the server when done.
 */
public final class FeasibilityProbe implements Listener {

    /** Worlds the "roads" part creates; they get roads like a normal world would. */
    public static final Set<String> ROAD_WORLDS = Set.of("probe_with", "probe_reverse");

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
        part("roads", this::roads);
        say("DONE");
        plugin.getServer().getScheduler().runTask(plugin, () -> plugin.getServer().shutdown());
    }

    private interface Part {
        void run() throws Exception;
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
        int r = Integer.getInteger("villageroads.radius", 10);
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

    private static boolean ground(Material m) {
        String n = m.name();
        return m.isSolid() && !Tag.LOGS.isTagged(m) && !Tag.LEAVES.isTagged(m) && !Tag.ICE.isTagged(m)
            && !n.contains("MUSHROOM") && !n.contains("BAMBOO") && !n.contains("MANGROVE_ROOTS") && !n.contains("CACTUS")
            && !n.contains("PUMPKIN") && !n.contains("MELON") && !n.contains("BEE_NEST") && !n.contains("COCOA");
    }

    // ---- the real planner: checks on every road, and a map image ---------------------------------

    private void network() throws Exception {
        int radius = Integer.getInteger("villageroads.map", 3000);
        NetworkPlanner planner = new NetworkPlanner(oracle, Settings.DEFAULT);
        long t = System.nanoTime();
        List<Road> roads = RoadMap.plan(planner, 0, 0, radius, pool);
        double planning = (System.nanoTime() - t) / 1e9;
        RoadMap.check(planner, roads).forEach(line -> say("network: %s", line));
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

    private void roads() throws Exception {
        int size = Integer.getInteger("villageroads.size", 24);
        NetworkPlanner planner = new NetworkPlanner(oracle, Settings.DEFAULT);
        var village = planner.villagesIn(-3000, -3000, 3000, 3000).stream()
            .max(java.util.Comparator.comparingInt((dev.villageroads.plan.VillageGraph.Node v) -> planner.links(v).size()).thenComparing(v -> v)).orElseThrow();
        int x0 = (village.x() >> 4) - size / 2, z0 = (village.z() >> 4) - size / 2;
        List<Road> near = planner.roadsNear(x0 * 16, z0 * 16, size * 16, 16);
        say("roads: around village %s, %d roads nearby", village, near.size());

        World without = onMain(() -> new WorldCreator("probe_without").seed(world.getSeed()).createWorld());
        World with = onMain(() -> new WorldCreator("probe_with").seed(world.getSeed()).createWorld());
        World reverse = onMain(() -> new WorldCreator("probe_reverse").seed(world.getSeed()).createWorld());
        if (size >= 24) generate(without, 3000, 3000, 14);  // warm up, only matters for timing
        double a = generate(without, x0, z0, size), b = generate(with, x0, z0, size);
        long t = System.nanoTime();
        List<CompletableFuture<?>> all = new ArrayList<>();
        for (int x = size - 1; x >= 0; x--) for (int z = size - 1; z >= 0; z--) all.add(reverse.getChunkAtAsync(x0 + x, z0 + z, true));
        CompletableFuture.allOf(all.toArray(CompletableFuture[]::new)).get(240, TimeUnit.SECONDS);
        say("roads: %d chunks; without roads %.1f s, with roads and nothing planned yet %.1f s, in reverse order %.1f s",
            size * size, a, b, (System.nanoTime() - t) / 1e9);

        var plains = snapshots(without, x0, z0, size);
        var withs = snapshots(with, x0, z0, size);
        var reverses = snapshots(reverse, x0, z0, size);
        Set<Long> centre = new java.util.HashSet<>();
        Map<Long, Road.Point> middle = new HashMap<>();
        for (Road road : near) for (int i = 1; i < road.points().size(); i++) {
            Road.Point p = road.points().get(i - 1), q = road.points().get(i);
            if (p.kind() != Road.Kind.ROAD || q.kind() != Road.Kind.ROAD) continue;
            for (int k = 0; k < 8; k++) {
                int x = (int) Math.floor(p.x() + (q.x() - p.x()) * k / 8), z = (int) Math.floor(p.z() + (q.z() - p.z()) * k / 8);
                if (centre.add(key(x, z))) middle.put(key(x, z), p);
            }
        }
        Set<Long> beside = new java.util.HashSet<>();
        for (long c : centre) for (int dx = -3; dx <= 3; dx++) for (int dz = -3; dz <= 3; dz++) beside.add(key((int) (c >> 32) + dx, (int) c + dz));
        List<dev.villageroads.terrain.TerrainOracle.Box> houses = near.stream().flatMap(o -> o.link() == null ? java.util.stream.Stream.of(o.village()) : java.util.stream.Stream.of(o.link().a(), o.link().b()))
            .distinct().flatMap(v -> planner.layout(v).pieces().stream()).toList();
        Set<Material> paving = Set.of(Material.DIRT_PATH, Material.COARSE_DIRT, Material.GRAVEL);
        int expected = 0, paved = 0, border = 0, borderPaved = 0, inHouse = 0, inExcluded = 0, differs = 0, columns = 0, blocked = 0, drained = 0, floating = 0, floatingBefore = 0, jumps = 0;
        Map<String, Integer> missing = new TreeMap<>(), blockers = new TreeMap<>();
        int scale = 3;
        var image = new java.awt.image.BufferedImage(size * 16 * scale, size * 16 * scale, java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int cx = 0; cx < size; cx++) for (int cz = 0; cz < size; cz++) {
            ChunkSnapshot plain = plains.get(cx * size + cz).get(), road = withs.get(cx * size + cz).get(), back = reverses.get(cx * size + cz).get();
            boolean inner = cx > 0 && cz > 0 && cx < size - 1 && cz < size - 1;
            for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) {
                int bx = (x0 + cx) * 16 + x, bz = (z0 + cz) * 16 + z;
                paint(image, road, x, z, cx * 16 + x, cz * 16 + z, scale);
                if (!inner) continue;
                int y = land(road, x, z), yPlain = land(plain, x, z);
                boolean isPaved = beside.contains(key(bx, bz)) && paving.contains(road.getBlockType(x, y, z)) && !plain.getBlockType(x, y, z).equals(road.getBlockType(x, y, z));
                boolean alsoBack = y == land(back, x, z) && road.getBlockType(x, y, z) == back.getBlockType(x, y, z);
                if (isPaved && !alsoBack) {
                    differs++;
                    int yb = land(back, x, z);
                    say("roads: differs at %d %d: %s at %d, reverse %s at %d, without roads %s at %d; above: %s / %s / %s; in the middle %s", bx, bz, road.getBlockType(x, y, z), y,
                        back.getBlockType(x, yb, z), yb, plain.getBlockType(x, yPlain, z), yPlain, road.getBlockType(x, y + 1, z), back.getBlockType(x, yb + 1, z), plain.getBlockType(x, yPlain + 1, z), centre.contains(key(bx, bz)));
                }
                if (beside.contains(key(bx, bz)) && isWater(plain, x, yPlain + 1, z) && !isWater(road, x, yPlain + 1, z)) drained++;
                if (isPaved) {
                    columns++;
                    if (houses.stream().anyMatch(h -> h.near(bx + 0.5, bz + 0.5, -0.01))) inHouse++;
                    if (Settings.DEFAULT.excludedBiomes().contains(oracle.biome(bx, y, bz))) inExcluded++;
                    for (int h = 1; h <= 4; h++) if (!road.getBlockType(x, y + h, z).isAir()) { blocked++; blockers.merge(road.getBlockType(x, y + h, z).name(), 1, Integer::sum); break; }
                }
                Road.Point p = middle.get(key(bx, bz));
                if (p != null) {
                    boolean edge = x == 0 || z == 0 || x == 15 || z == 15;
                    boolean ok = paving.contains(road.getBlockType(x, y, z));
                    expected++;
                    if (!ok) say("roads: not paved at %d %d, in a village piece: %s", bx, bz, houses.stream().anyMatch(h -> h.near(bx + 0.5, bz + 0.5, 0)));
                    if (ok) paved++; else missing.merge(road.getBlockType(x, y, z) + (y < p.y() - 6 ? " in pit" : "") + (road.getBlockType(x, y + 1, z) == Material.WATER ? " under water" : ""), 1, Integer::sum);
                    if (edge) { border++; if (ok) borderPaved++; }
                }
                floating += floatingLogs(road, x, z);
                floatingBefore += floatingLogs(plain, x, z);
            }
        }
        say("roads: middle line paved %d of %d blocks (%.1f%%), at chunk borders %.1f%%; not paved: %s", paved, expected, pct(paved, Math.max(1, expected)), pct(borderPaved, Math.max(1, border)), missing);
        say("roads: %d paved columns; different in reverse order %d, in a village piece %d, in jungle or swamp %d, blocked headroom %d %s, water removed %d", columns, differs, inHouse, inExcluded, blocked, blockers, drained);
        say("roads: tree trunks resting on nothing: %d with roads, %d without", floating, floatingBefore);
        java.nio.file.Path file = plugin.getDataPath().resolve("maps/real.png");
        java.nio.file.Files.createDirectories(file.getParent());
        javax.imageio.ImageIO.write(image, "png", file.toFile());
    }

    private static long key(int x, int z) {
        return ((long) x << 32) | (z & 0xffffffffL);
    }

    private static List<CompletableFuture<ChunkSnapshot>> snapshots(World w, int x0, int z0, int size) {
        List<CompletableFuture<ChunkSnapshot>> out = new ArrayList<>();
        for (int x = 0; x < size; x++) for (int z = 0; z < size; z++) {
            out.add(w.getChunkAtAsync(x0 + x, z0 + z, true).thenApply(c -> c.getChunkSnapshot(true, true, false)));
        }
        return out;
    }

    private static boolean isWater(ChunkSnapshot c, int x, int y, int z) {
        return Set.of(Material.WATER, Material.SEAGRASS, Material.TALL_SEAGRASS, Material.KELP, Material.KELP_PLANT).contains(c.getBlockType(x, y, z));
    }

    private static int land(ChunkSnapshot c, int x, int z) {
        int y = c.getHighestBlockYAt(x, z);
        while (y > -60 && !ground(c.getBlockType(x, y, z))) y--;
        return y;
    }

    private static int floatingLogs(ChunkSnapshot c, int x, int z) {
        int y = c.getHighestBlockYAt(x, z), n = 0;
        for (int k = y; k > y - 30 && k > -60; k--) if (Tag.LOGS.isTagged(c.getBlockType(x, k, z)) && c.getBlockType(x, k - 1, z).isAir()) n++;
        return n;
    }

    private static void paint(java.awt.image.BufferedImage image, ChunkSnapshot c, int x, int z, int px, int pz, int scale) {
        int y = c.getHighestBlockYAt(x, z);
        while (y > -60 && c.getBlockData(x, y, z).getMapColor().asRGB() == 0) y--;
        int rgb = c.getBlockData(x, y, z).getMapColor().asRGB();
        Material m = c.getBlockType(x, y, z);
        if (m == Material.DIRT_PATH) rgb = 0xc9a45c;
        int north = z > 0 ? c.getHighestBlockYAt(x, z - 1) : c.getHighestBlockYAt(x, z);
        double f = Math.clamp(0.88 + (c.getHighestBlockYAt(x, z) - north) * 0.06, 0.6, 1.1);
        int r = (int) Math.min(255, (rgb >> 16 & 255) * f), g = (int) Math.min(255, (rgb >> 8 & 255) * f), b = (int) Math.min(255, (rgb & 255) * f);
        for (int i = 0; i < scale; i++) for (int j = 0; j < scale; j++) image.setRGB(px * scale + i, pz * scale + j, r << 16 | g << 8 | b);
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
