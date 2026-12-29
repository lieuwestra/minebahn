package dev.minebahn.probe;

import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.type.Slab;
import org.bukkit.block.data.type.Stairs;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** A square of generated chunks, read by world position. */
final class Blocks {
    final int minX, minZ, size;
    private final ChunkSnapshot[] chunks;
    private final int side;

    Blocks(List<CompletableFuture<ChunkSnapshot>> snapshots, int chunkX, int chunkZ, int side) throws Exception {
        this.side = side;
        minX = chunkX * 16;
        minZ = chunkZ * 16;
        size = side * 16;
        chunks = new ChunkSnapshot[snapshots.size()];
        for (int i = 0; i < chunks.length; i++) {
            chunks[i] = snapshots.get(i).get();
        }
    }

    boolean contains(int x, int z, int margin) {
        return x >= minX + margin && x < minX + size - margin && z >= minZ + margin && z < minZ + size - margin;
    }

    private ChunkSnapshot chunk(int x, int z) {
        return chunks[((x - minX) >> 4) * side + ((z - minZ) >> 4)];
    }

    BlockData data(int x, int y, int z) { return chunk(x, z).getBlockData(x & 15, y, z & 15); }

    Material type(int x, int y, int z) { return chunk(x, z).getBlockType(x & 15, y, z & 15); }

    int highest(int x, int z) { return chunk(x, z).getHighestBlockYAt(x & 15, z & 15); }

    /** The highest block that is not part of a tree, plant or water. */
    int land(int x, int z) {
        int y = highest(x, z);
        while (y > -60 && !FeasibilityProbe.ground(type(x, y, z))) y--;
        return y;
    }

    boolean water(int x, int y, int z) {
        return switch (type(x, y, z)) {
            case WATER, SEAGRASS, TALL_SEAGRASS, KELP, KELP_PLANT -> true;
            default -> false;
        };
    }

    boolean floatingLog(int x, int z) {
        for (int k = highest(x, z), low = Math.max(-60, k - 30); k > low; k--) {
            if (Tag.LOGS.isTagged(type(x, k, z)) && type(x, k - 1, z).isAir()) return true;
        }
        return false;
    }

    private int color(int x, int y, int z) {
        Material m = type(x, y, z);
        // Sandstone has the same map colour as sand, which would hide the road.
        if (m.name().contains("SANDSTONE")) return 0xcfae6e;
        return m == Material.DIRT_PATH ? 0xc9a45c : data(x, y, z).getMapColor().asRGB() & 0xffffff;
    }

    BufferedImage fromAbove(int scale) {
        var image = new BufferedImage(size * scale, size * scale, BufferedImage.TYPE_INT_RGB);
        for (int px = 0; px < size; px++) for (int pz = 0; pz < size; pz++) {
            int x = minX + px, z = minZ + pz, y = highest(x, z);
            while (y > -60 && color(x, y, z) == 0) y--;
            int rgb = shade(color(x, y, z), Math.clamp(0.88 + (highest(x, z) - highest(x, pz > 0 ? z - 1 : z)) * 0.06, 0.6, 1.1)).getRGB();
            for (int i = 0; i < scale; i++) for (int j = 0; j < scale; j++) image.setRGB(px * scale + i, pz * scale + j, rgb);
        }
        return image;
    }

    /** Looks down at an angle from the south east. Trees are left out, as they would hide the road. */
    BufferedImage fromTheSide(int x0, int z0, int blocks, int s) {
        int low = 320, high = -60;
        int[][] tops = new int[blocks][blocks];
        for (int i = 0; i < blocks; i++) for (int j = 0; j < blocks; j++) {
            int y = land(x0 + i, z0 + j);
            while (water(x0 + i, y + 1, z0 + j) || Tag.ICE.isTagged(type(x0 + i, y + 1, z0 + j))) y++;
            tops[i][j] = y;
            low = Math.min(low, y);
            high = Math.max(high, y);
        }
        low = Math.max(low, high - 60);
        var image = new BufferedImage(blocks * 2 * s, blocks * s + (high - low + 4) * s, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(new Color(0xbfd8ee));
        g.fillRect(0, 0, image.getWidth(), image.getHeight());
        for (int sum = 0; sum <= 2 * blocks - 2; sum++) for (int i = Math.max(0, sum - blocks + 1); i <= Math.min(blocks - 1, sum); i++) {
            int j = sum - i, x = x0 + i, z = z0 + j;
            int px = (i - j + blocks) * s, base = (i + j) * s / 2 + (high + 3) * s;
            for (int y = low; y <= tops[i][j]; y++) {
                if (y < tops[i][j] - 1 && i < blocks - 1 && j < blocks - 1 && y < Math.min(tops[i + 1][j], tops[i][j + 1]) - 1
                    && !type(x, y + 1, z).isAir()) continue;
                BlockData data = data(x, y, z);
                if (data.getMaterial().isAir()) continue;
                int rgb = color(x, y, z);
                if (data instanceof Slab slab && slab.getType() == Slab.Type.BOTTOM) {
                    box(g, px, base - y * s, s, s / 2, rgb);
                } else if (data instanceof Stairs stairs && stairs.getHalf() == Bisected.Half.BOTTOM) {
                    box(g, px, base - y * s, s, s / 2, rgb);
                    // The high half, drawn as a smaller box on the side the stairs face.
                    int dx = stairs.getFacing().getModX(), dz = stairs.getFacing().getModZ();
                    box(g, px + (dx - dz) * s / 4, base - y * s - s / 2 + (dx + dz) * s / 8, s * 3 / 4, s / 2, rgb);
                } else {
                    box(g, px, base - y * s, s, s, rgb);
                }
            }
        }
        g.dispose();
        return image;
    }

    /** A box standing with its bottom centre at the given place. */
    private static void box(Graphics2D g, int x, int y, int s, int height, int rgb) {
        int h = s / 2, top = y - height;
        g.setColor(shade(rgb, 0.62));
        g.fillPolygon(new int[]{x - s, x, x, x - s}, new int[]{top, top + h, y + h, y}, 4);
        g.setColor(shade(rgb, 0.78));
        g.fillPolygon(new int[]{x + s, x, x, x + s}, new int[]{top, top + h, y + h, y}, 4);
        g.setColor(shade(rgb, 1));
        g.fillPolygon(new int[]{x, x + s, x, x - s}, new int[]{top - h, top, top + h, top}, 4);
    }

    private static Color shade(int rgb, double f) {
        return new Color((int) Math.min(255, (rgb >> 16 & 255) * f), (int) Math.min(255, (rgb >> 8 & 255) * f), (int) Math.min(255, (rgb & 255) * f));
    }
}
