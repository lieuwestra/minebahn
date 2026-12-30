package dev.minebahn.terrain;

import com.mojang.serialization.JsonOps;
import dev.minebahn.plan.Memo;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.StructureTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.NoiseColumn;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.JigsawBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseChunk;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.pools.JigsawJunction;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.BiFunction;

/** The only class that uses server internals (decision D2). */
public final class PaperTerrainOracle implements TerrainOracle {

    /** Structures can stick out this far from the chunk they start in. */
    private static final int OBSTACLE_REACH = 128;

    /** Most land surface lies between these heights. */
    private static final int USUAL_LOW = 48;
    private static final int USUAL_HIGH = 112;
    /** Land this high can have overhangs above it that reach out of the usual slice. */
    private static final int MOUNTAIN = 88;

    /** Structures that end this far below the surface are not in the way. */
    private static final int BURIED = 8;

    private final ServerLevel level;
    private final ChunkGenerator generator;
    private final ChunkGeneratorStructureState state;
    private final Holder<StructureSet> villageSet;
    private final RandomSpreadStructurePlacement placement;
    private final BiomeManager biomes;
    private final List<StructureSet> obstacleSets;
    private final Memo<ObstacleKey, Optional<Box>> obstacles = new Memo<>(5_000, this::findObstacle);
    /** Predicted villages with their type, by the chunk they start in. */
    private final Memo<ChunkPos, Optional<Start>> starts = new Memo<>(200, this::findStart);

    private record Start(StructureSet.StructureSelectionEntry entry, StructureStart start) {}

    public PaperTerrainOracle(World world) {
        level = ((CraftWorld) world).getHandle();
        generator = level.getChunkSource().getGenerator();
        state = level.getChunkSource().getGeneratorState();
        villageSet = state.possibleStructureSets().stream()
            .filter(set -> set.value().placement() instanceof RandomSpreadStructurePlacement)
            .filter(set -> set.value().structures().stream().anyMatch(e -> e.structure().is(StructureTags.VILLAGE)))
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("World " + world.getName() + " generates no villages"));
        placement = (RandomSpreadStructurePlacement) villageSet.value().placement();
        obstacleSets = state.possibleStructureSets().stream().filter(set -> set != villageSet).map(Holder::value)
            .filter(set -> set.placement() instanceof RandomSpreadStructurePlacement)
            .filter(set -> set.structures().stream().anyMatch(
                e -> e.structure().value().step() == GenerationStep.Decoration.SURFACE_STRUCTURES))
            .toList();
        biomes = new BiomeManager(
            generator.getBiomeSource().createUncachedResolver(state.randomState()),
            BiomeManager.obfuscateSeed(level.getSeed()));
    }

    /**
     * Changes whenever anything changes that the answers of this class depend on: the seed, the kind of world,
     * the Minecraft version, data packs that change world generation, and structure seeds in the server's own settings.
     *
     * @param dataPacks from {@link #dataPacks}
     */
    public String fingerprint(String dataPacks) throws IOException {
        var json = ChunkGenerator.CODEC.encodeStart(RegistryOps.create(JsonOps.INSTANCE, level.registryAccess()), generator)
            .getOrThrow(IOException::new);
        List<String> placements = new ArrayList<>();
        // Where a few candidates of every kind of structure lie shows its spacing and seed.
        for (Holder<StructureSet> set : state.possibleStructureSets()) {
            if (set.value().placement() instanceof RandomSpreadStructurePlacement spread) {
                StringBuilder text = new StringBuilder(spread.spacing() + " " + spread.separation());
                for (int k = 1; k <= 3; k++) {
                    text.append(' ').append(spread.getPotentialStructureChunk(state.getLevelSeed(), k * spread.spacing(), -k * spread.spacing()));
                }
                placements.add(text.toString());
            }
        }
        placements.sort(null);
        MessageDigest hash = sha256();
        hash.update((level.getServer().getServerVersion() + " " + level.getSeed() + " " + json + " " + placements + " " + dataPacks).getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(hash.digest());
    }

    /**
     * Identifies the data packs that change world generation. Only right while the server starts: later changes to data
     * packs are visible here at once, but only count for world generation after a restart.
     */
    public static String dataPacks() throws IOException {
        MessageDigest hash = sha256();
        for (String folder : new String[]{"worldgen", "structure", "tags/worldgen", "dimension", "dimension_type"}) {
            var files = new TreeMap<>(MinecraftServer.getServer().getResourceManager().listResources(folder, id -> true));
            for (var file : files.entrySet()) {
                if (!file.getValue().sourcePackId().equals("vanilla")) {
                    hash.update(file.getKey().toString().getBytes(StandardCharsets.UTF_8));
                    try (InputStream in = file.getValue().open()) {
                        hash.update(in.readAllBytes());
                    }
                }
            }
        }
        return HexFormat.of().formatHex(hash.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every Java has it
        }
    }

    @Override
    public int cellSizeChunks() {
        return placement.spacing();
    }

    private ChunkPos candidateChunk(Cell cell) {
        return placement.getPotentialStructureChunk(
            state.getLevelSeed(), cell.x() * placement.spacing(), cell.z() * placement.spacing());
    }

    @Override
    public Pos candidate(Cell cell) {
        ChunkPos pos = candidateChunk(cell);
        return new Pos(pos.getMiddleBlockX(), generator.getSeaLevel(), pos.getMiddleBlockZ());
    }

    @Override
    public boolean hasVillage(Cell cell) {
        return pick(cell, (entry, pos) -> entry.structure().value().findValidGenerationPoint(context(entry, pos)).isPresent()
            ? Optional.of(entry.structure().is(StructureTags.VILLAGE)) : Optional.empty()).orElse(false);
    }

    @Override
    public Optional<Village> village(Cell cell) {
        return starts.get(candidateChunk(cell)).map(found -> describe(found.entry, found.start));
    }

    private Optional<Start> findStart(ChunkPos chunk) {
        return pick(villageSet.value(), placement, chunk, (entry, pos) -> Optional.of(start(entry, pos)).filter(StructureStart::isValid)
            .map(start -> new Start(entry, start))).filter(found -> found.entry.structure().is(StructureTags.VILLAGE));
    }

    /** Mirrors ChunkGenerator.createStructures: weighted picks until one variant accepts the location. */
    private <T> Optional<T> pick(Cell cell, BiFunction<StructureSet.StructureSelectionEntry, ChunkPos, Optional<T>> attempt) {
        return pick(villageSet.value(), placement, candidateChunk(cell), attempt);
    }

    private <T> Optional<T> pick(StructureSet set, RandomSpreadStructurePlacement placement, ChunkPos pos,
                                 BiFunction<StructureSet.StructureSelectionEntry, ChunkPos, Optional<T>> attempt) {
        var key = placement instanceof ChunkGeneratorStructureState.KeyedRandomSpreadStructurePlacement keyed ? keyed.key : null;
        if (!placement.isStructureChunk(state, pos.x(), pos.z(), key)) {
            return Optional.empty();
        }
        List<StructureSet.StructureSelectionEntry> entries = new ArrayList<>(set.structures());
        WorldgenRandom random = new WorldgenRandom(new LegacyRandomSource(0L));
        random.setLargeFeatureSeed(state.getLevelSeed(), pos.x(), pos.z());
        int total = entries.stream().mapToInt(StructureSet.StructureSelectionEntry::weight).sum();
        while (!entries.isEmpty()) {
            int index = 0;
            if (set.structures().size() > 1) {
                int roll = random.nextInt(total);
                while ((roll -= entries.get(index).weight()) >= 0) {
                    index++;
                }
            }
            StructureSet.StructureSelectionEntry entry = entries.remove(index);
            total -= entry.weight();
            Optional<T> result = attempt.apply(entry, pos);
            if (result.isPresent()) {
                return result;
            }
        }
        return Optional.empty();
    }

    private StructureStart start(StructureSet.StructureSelectionEntry entry, ChunkPos pos) {
        var structure = entry.structure().value();
        var sampler = state.randomState().createClimateSampler(
            net.minecraft.world.level.levelgen.densityfunction.SamplerContext.builder().enableCaches().build());
        return structure.generate(entry.structure(), level.dimension(), level.registryAccess(), generator,
            generator.getBiomeSource(), sampler, state.randomState(), level.getServer().getStructureTemplateManager(),
            state.getLevelSeed(), pos, 0, level, structure.biomes()::contains);
    }

    private Structure.GenerationContext context(StructureSet.StructureSelectionEntry entry, ChunkPos pos) {
        var sampler = state.randomState().createClimateSampler(
            net.minecraft.world.level.levelgen.densityfunction.SamplerContext.builder().enableCaches().build());
        return new Structure.GenerationContext(level.registryAccess(), generator, generator.getBiomeSource(), sampler,
            state.randomState(), level.getServer().getStructureTemplateManager(), state.getLevelSeed(), pos, level,
            entry.structure().value().biomes()::contains);
    }

    private Village describe(StructureSet.StructureSelectionEntry entry, StructureStart start) {
        return describe(entry.structure().unwrapKey().orElseThrow().identifier().toString(), start);
    }

    public Village describe(String type, StructureStart start) {
        List<Box> pieces = new ArrayList<>();
        List<StreetEnd> ends = new ArrayList<>();
        for (StructurePiece piece : start.getPieces()) {
            pieces.add(box(piece.getBoundingBox()));
        }
        var templates = level.getServer().getStructureTemplateManager();
        for (StructurePiece piece : start.getPieces()) {
            if (!(piece instanceof PoolElementStructurePiece pool) || !pool.getElement().toString().contains("/streets/")) {
                continue;
            }
            // A street stops where one of its street connectors has no other piece in front of it.
            for (var jigsaw : pool.getElement().getShuffledJigsawBlocks(
                    templates, pool.getPosition(), pool.getRotation(), RandomSource.create(0L))) {
                Direction front = JigsawBlock.getFrontFacing(jigsaw.state());
                String target = jigsaw.pool().identifier().getPath();
                if (front.getAxis().isVertical() || !(target.endsWith("/streets"))) {
                    continue;
                }
                BlockPos at = jigsaw.pos();
                BlockPos next = at.relative(front);
                boolean continues = start.getPieces().stream().anyMatch(other -> other != piece
                    && other instanceof PoolElementStructurePiece p && p.getElement().toString().contains("/streets/")
                    && other.getBoundingBox().isInside(new BlockPos(next.getX(), other.getBoundingBox().minY(), next.getZ())));
                if (!continues) {
                    // Many streets are closed off by a small end cap; the road starts on its far side.
                    for (int guard = 0; guard < 16; guard++) {
                        BlockPos beyond = at.relative(front);
                        if (start.getPieces().stream().noneMatch(other -> isEndCap(other, beyond))) {
                            break;
                        }
                        at = beyond;
                    }
                    ends.add(new StreetEnd(new Pos(at.getX(), at.getY(), at.getZ()), front.getStepX(), front.getStepZ()));
                }
            }
        }
        return new Village(type, start.getChunkPos().x(), start.getChunkPos().z(),
            box(start.getBoundingBox()), List.copyOf(pieces), List.copyOf(ends));
    }

    private static boolean isEndCap(StructurePiece piece, BlockPos at) {
        BoundingBox box = piece.getBoundingBox();
        return piece instanceof PoolElementStructurePiece pool && pool.getElement().toString().contains("/terminators/")
            && box.isInside(new BlockPos(at.getX(), box.minY(), at.getZ()));
    }

    private static Box box(BoundingBox b) {
        return new Box(b.minX(), b.minY(), b.minZ(), b.maxX(), b.maxY(), b.maxZ());
    }

    private record ObstacleKey(int set, int cellX, int cellZ) {}

    @Override
    public List<Box> obstacles(int minX, int minZ, int maxX, int maxZ) {
        List<Box> found = new ArrayList<>();
        for (int i = 0; i < obstacleSets.size(); i++) {
            StructureSet set = obstacleSets.get(i);
            var spread = (RandomSpreadStructurePlacement) set.placement();
            int size = spread.spacing() * 16;
            for (int x = Math.floorDiv(minX - OBSTACLE_REACH, size); x <= Math.floorDiv(maxX + OBSTACLE_REACH, size); x++) {
                for (int z = Math.floorDiv(minZ - OBSTACLE_REACH, size); z <= Math.floorDiv(maxZ + OBSTACLE_REACH, size); z++) {
                    obstacles.get(new ObstacleKey(i, x, z)).filter(b -> b.maxX() >= minX && b.minX() <= maxX && b.maxZ() >= minZ && b.minZ() <= maxZ).ifPresent(found::add);
                }
            }
        }
        return found;
    }

    private Optional<Box> findObstacle(ObstacleKey key) {
        StructureSet set = obstacleSets.get(key.set);
        var spread = (RandomSpreadStructurePlacement) set.placement();
        ChunkPos pos = spread.getPotentialStructureChunk(state.getLevelSeed(), key.cellX * spread.spacing(), key.cellZ * spread.spacing());
        return pick(set, spread, pos, (entry, at) -> Optional.of(start(entry, at)).filter(StructureStart::isValid))
            .map(start -> box(start.getBoundingBox()))
            .filter(b -> b.maxY() > column((b.minX() + b.maxX()) / 2, (b.minZ() + b.maxZ()) / 2).groundY() - BURIED);
    }

    /**
     * Works through slices of the column, starting where the surface usually is. Computing a slice costs time in
     * proportion to its height, so this is several times faster than looking at the whole column.
     */
    @Override
    public Column column(int x, int z) {
        return column(x, z, Beardifier.EMPTY);
    }

    @Override
    public Column column(int x, int z, Village village) {
        return column(x, z, starts.get(new ChunkPos(village.chunkX(), village.chunkZ()))
            .map(found -> shaping(found.start, new ChunkPos(x >> 4, z >> 4))).orElse(Beardifier.EMPTY));
    }

    /** Mirrors Beardifier.forStructuresInChunk, which needs generated chunks. */
    private static Beardifier shaping(StructureStart start, ChunkPos chunk) {
        TerrainAdjustment adjustment = start.getStructure().terrainAdaptation();
        if (adjustment == TerrainAdjustment.NONE) {
            return Beardifier.EMPTY;
        }
        int reach = Beardifier.BEARD_KERNEL_RADIUS, minX = chunk.getMinBlockX(), minZ = chunk.getMinBlockZ();
        List<Beardifier.Rigid> rigid = new ArrayList<>();
        List<JigsawJunction> junctions = new ArrayList<>();
        List<BoundingBox> boxes = new ArrayList<>();
        for (StructurePiece piece : start.getPieces()) {
            if (!piece.isCloseToChunk(chunk, reach)) {
                continue;
            }
            if (!(piece instanceof PoolElementStructurePiece pool)) {
                rigid.add(new Beardifier.Rigid(piece.getBoundingBox(), adjustment, 0));
                boxes.add(piece.getBoundingBox());
                continue;
            }
            if (pool.getElement().getProjection() == StructureTemplatePool.Projection.RIGID) {
                rigid.add(new Beardifier.Rigid(pool.getBoundingBox(), adjustment, pool.getGroundLevelDelta()));
                boxes.add(pool.getBoundingBox());
            }
            for (JigsawJunction junction : pool.getJunctions()) {
                int x = junction.getSourceX(), z = junction.getSourceZ();
                if (x > minX - reach && z > minZ - reach && x < minX + 15 + reach && z < minZ + 15 + reach) {
                    junctions.add(junction);
                    boxes.add(new BoundingBox(new BlockPos(x, junction.getSourceGroundY(), z)));
                }
            }
        }
        return boxes.isEmpty() ? Beardifier.EMPTY : new Beardifier(rigid, junctions, BoundingBox.encapsulatingBoxes(boxes).orElseThrow().inflatedBy(2 * reach));
    }

    private Column column(int x, int z, Beardifier shaping) {
        int bottom = level.getMinY(), top = level.getMaxY() + 1;
        if (bottom > USUAL_LOW || top < USUAL_HIGH) {
            return wholeColumn(x, z, shaping);
        }
        Column usual = slice(x, z, USUAL_LOW, USUAL_HIGH, shaping);
        if (usual != null && usual.surfaceY() >= MOUNTAIN) {
            Column above = slice(x, z, USUAL_HIGH, top, shaping);
            if (above != null) {
                return above.groundY() >= USUAL_HIGH ? above : new Column(usual.groundY(), above.surfaceY());
            }
        }
        if (usual != null && usual.groundY() >= USUAL_LOW) {
            return usual;
        }
        Column below = slice(x, z, bottom, USUAL_LOW, shaping);
        int ground = below == null ? bottom : below.groundY();
        int surface = usual != null ? usual.surfaceY() : below == null ? bottom : below.surfaceY();
        return new Column(Math.max(ground, bottom), surface);
    }

    /** The slow but simple version of {@link #column}, used to check it. */
    public Column wholeColumn(int x, int z) {
        return wholeColumn(x, z, Beardifier.EMPTY);
    }

    private Column wholeColumn(int x, int z, Beardifier shaping) {
        Column column = slice(x, z, level.getMinY(), level.getMaxY() + 1, shaping);
        return column == null ? new Column(level.getMinY(), level.getMinY()) : new Column(Math.max(column.groundY(), level.getMinY()), column.surfaceY());
    }

    /** Looks at heights from low (included) to high (excluded). Null if empty; ground is low - 1 if there is only fluid. */
    private Column slice(int x, int z, int low, int high, Beardifier shaping) {
        NoiseColumn column = shaping == Beardifier.EMPTY || !(generator instanceof NoiseBasedChunkGenerator noise)
            ? generator.getBaseColumn(x, z, LevelHeightAccessor.create(low, high - low), state.randomState())
            : shapedColumn(noise.generatorSettings().value(), x, z, LevelHeightAccessor.create(low, high - low), shaping);
        int surface = Integer.MIN_VALUE;
        for (int y = high - 1; y >= low; y--) {
            BlockState block = column.getBlock(y);
            if (block.isAir()) {
                continue;
            }
            if (surface == Integer.MIN_VALUE) {
                surface = y;
            }
            if (block.getFluidState().isEmpty()) {
                return new Column(y, surface);
            }
        }
        return surface == Integer.MIN_VALUE ? null : new Column(low - 1, surface);
    }

    /** Mirrors NoiseBasedChunkGenerator.iterateNoiseColumn, which leaves structures out. */
    private NoiseColumn shapedColumn(NoiseGeneratorSettings settings, int x, int z, LevelHeightAccessor heights, Beardifier shaping) {
        var noise = settings.noiseSettings().clampToHeightAccessor(heights);
        BlockState[] blocks = new BlockState[Math.max(0, noise.height())];
        if (blocks.length > 0) {
            var volume = new DensityVolume(1, noise.height(), 1, x, noise.minY(), z);
            var lava = new Aquifer.FluidStatus(-54, Blocks.LAVA.defaultBlockState());
            var sea = new Aquifer.FluidStatus(settings.seaLevel(), settings.defaultFluid());
            Aquifer.FluidPicker fluids = (fx, fy, fz) -> fy < Math.min(-54, settings.seaLevel()) ? lava : sea;
            try (NoiseChunk chunk = new NoiseChunk(state.randomState(), shaping, settings, fluids, Blender.empty(), volume);
                 var density = chunk.cachingSamplers().get(settings.noiseRouter().finalDensity()).sampleVolume(chunk.volume())) {
                // From the top down, like the game does: the aquifer remembers what it saw.
                for (int i = volume.sizeY() - 1; i >= 0; i--) {
                    BlockState block = chunk.aquifer().computeSubstance(x, volume.blockY(i), z, density.get(volume.indexUnchecked(0, i, 0)));
                    blocks[i] = block == null ? settings.defaultBlock() : block;
                }
            }
        }
        return new NoiseColumn(noise.minY(), blocks);
    }

    @Override
    public boolean freezes(int x, int y, int z) {
        BlockPos pos = new BlockPos(x, y, z);
        return biomes.getBiome(pos).value().coldEnoughToSnow(pos, generator.getSeaLevel());
    }

    @Override
    public String biome(int x, int y, int z) {
        return biomes.getBiome(new BlockPos(x, y, z)).unwrapKey().orElseThrow().identifier().toString();
    }
}
