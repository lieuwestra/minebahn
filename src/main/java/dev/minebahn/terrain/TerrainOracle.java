package dev.minebahn.terrain;

import java.util.List;
import java.util.Optional;

/**
 * Answers questions about land that may not have been generated yet.
 * Implementations must be thread safe and must never load or generate chunks.
 */
public interface TerrainOracle {

    /** One square of the village placement grid; holds at most one village candidate. */
    record Cell(int x, int z) {}

    record Pos(int x, int y, int z) {}

    /** A place where a village street stops, with the horizontal direction it points to. */
    record StreetEnd(Pos pos, int dirX, int dirZ) {}

    record Box(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        /** Whether a point lies within {@code margin} blocks of this box, seen from above. */
        public boolean near(double x, double z, double margin) {
            return x >= minX - margin && x <= maxX + 1 + margin && z >= minZ - margin && z <= maxZ + 1 + margin;
        }
    }

    record Village(String type, int chunkX, int chunkZ, Box bounds, List<Box> pieces, List<StreetEnd> streetEnds) {
        public int centerX() { return (bounds.minX + bounds.maxX) / 2; }
        public int centerZ() { return (bounds.minZ + bounds.maxZ) / 2; }
    }

    /**
     * Predicted land at one block column.
     *
     * @param groundY  highest solid block, before caves, trees and surface details
     * @param surfaceY highest solid or fluid block
     */
    record Column(int groundY, int surfaceY) {
        public boolean water() { return surfaceY > groundY; }
        public int waterDepth() { return surfaceY - groundY; }
    }

    int cellSizeChunks();

    /** Block position of the middle of the cell's candidate chunk. */
    Pos candidate(Cell cell);

    /** Whether a village will generate in this cell. Much cheaper than {@link #village}. */
    boolean hasVillage(Cell cell);

    /** The full layout of the village that will generate in this cell, if any. Expensive: assembles every building. */
    Optional<Village> village(Cell cell);

    /** Boxes around other surface structures, such as temples and outposts, whose box touches the given area. */
    List<Box> obstacles(int minX, int minZ, int maxX, int maxZ);

    Column column(int x, int z);

    /** Like {@link #column(int, int)}, including how the game reshapes the land around the buildings of this village. */
    default Column column(int x, int z, Village village) {
        return column(x, z);
    }

    /** Whether water at this place gets a layer of ice during generation. */
    boolean freezes(int x, int y, int z);

    /** Biome key such as {@code minecraft:plains}. */
    String biome(int x, int y, int z);
}
