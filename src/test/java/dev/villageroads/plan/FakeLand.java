package dev.villageroads.plan;

import dev.villageroads.terrain.TerrainOracle;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;

/** A small made-up world: hills, a winding river, a wide lake, a strip of jungle and an ocean in the west. */
class FakeLand implements TerrainOracle {
    static final int SEA = 62;
    final long seed;
    double villageChance = 0.5;

    FakeLand(long seed) {
        this.seed = seed;
    }

    @Override public int cellSizeChunks() { return 34; }

    private Random random(Cell cell) {
        return new Random(seed * 31 + cell.x() * 341873128712L + cell.z() * 132897987541L);
    }

    @Override public Pos candidate(Cell cell) {
        Random r = random(cell);
        r.nextInt();
        return new Pos((cell.x() * 34 + r.nextInt(26)) * 16 + 8, SEA, (cell.z() * 34 + r.nextInt(26)) * 16 + 8);
    }

    @Override public boolean hasVillage(Cell cell) {
        Pos p = candidate(cell);
        Random r = random(cell);
        r.nextInt(); r.nextInt(); r.nextInt(); r.nextInt();
        return r.nextDouble() < villageChance && !column(p.x(), p.z()).water() && !biome(p.x(), 0, p.z()).contains("jungle");
    }

    @Override public Optional<Village> village(Cell cell) {
        if (!hasVillage(cell)) return Optional.empty();
        Pos c = candidate(cell);
        List<Box> pieces = new ArrayList<>(List.of(box(c.x() - 40, c.z() - 1, c.x() + 40, c.z() + 1), box(c.x() - 1, c.z() - 40, c.x() + 1, c.z() + 40)));
        for (int dx : new int[]{-20, 12}) for (int dz : new int[]{-20, 12}) pieces.add(box(c.x() + dx, c.z() + dz, c.x() + dx + 8, c.z() + dz + 8));
        List<StreetEnd> ends = List.of(
            new StreetEnd(new Pos(c.x() - 40, 70, c.z()), -1, 0), new StreetEnd(new Pos(c.x() + 40, 70, c.z()), 1, 0),
            new StreetEnd(new Pos(c.x(), 70, c.z() - 40), 0, -1), new StreetEnd(new Pos(c.x(), 70, c.z() + 40), 0, 1));
        return Optional.of(new Village("test:village", c.x() >> 4, c.z() >> 4, box(c.x() - 40, c.z() - 40, c.x() + 40, c.z() + 40), pieces, ends));
    }

    static Box box(int x0, int z0, int x1, int z1) { return new Box(x0, 60, z0, x1, 80, z1); }

    @Override public List<Box> obstacles(int minX, int minZ, int maxX, int maxZ) { return List.of(); }

    @Override public Column column(int x, int z) {
        double river = Math.abs(z - 700 - 200 * StrictMath.sin(x / 400.0));
        boolean lake = (x - 2200.0) * (x - 2200.0) + (z - 2300.0) * (z - 2300.0) < 260 * 260;
        if (river < 8 || lake || x < -1500) return new Column(SEA - 6, SEA);
        int y = (int) (72 + 7 * StrictMath.sin(x / 90.0) + 6 * StrictMath.cos(z / 70.0));
        return new Column(y, y);
    }

    @Override public boolean freezes(int x, int y, int z) { return false; }

    @Override public String biome(int x, int y, int z) {
        if (x < -1500) return "minecraft:ocean";
        if (x > 900 && x < 1100) return "minecraft:jungle";
        return "minecraft:plains";
    }
}
