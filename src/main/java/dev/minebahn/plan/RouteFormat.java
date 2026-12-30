package dev.minebahn.plan;

import dev.minebahn.plan.Road.Dock;
import dev.minebahn.plan.Road.Kind;
import dev.minebahn.plan.Road.Point;
import dev.minebahn.plan.VillageGraph.Link;
import dev.minebahn.plan.VillageGraph.Node;
import dev.minebahn.terrain.TerrainOracle.Box;
import dev.minebahn.terrain.TerrainOracle.Pos;
import dev.minebahn.terrain.TerrainOracle.StreetEnd;
import dev.minebahn.terrain.TerrainOracle.Village;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Turns plans into bytes and back, without losing anything: a road that was read must equal the one that was planned. */
final class RouteFormat {

    private RouteFormat() {}

    private interface Item<T> {
        T read(DataInputStream in) throws IOException;
    }

    private static <T> List<T> readList(DataInputStream in, Item<T> item) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > in.available()) {
            throw new IOException("Impossible length " + count);
        }
        List<T> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            out.add(item.read(in));
        }
        return List.copyOf(out);
    }

    static void write(DataOutputStream out, Road road) throws IOException {
        out.writeInt(road.points().size());
        for (Point p : road.points()) {
            out.writeDouble(p.x());
            out.writeDouble(p.z());
            out.writeInt(p.ground());
            out.writeDouble(p.y());
            out.writeByte(p.kind().ordinal());
        }
        out.writeInt(road.docks().size());
        for (Dock d : road.docks()) {
            out.writeDouble(d.x());
            out.writeDouble(d.z());
            out.writeDouble(d.dirX());
            out.writeDouble(d.dirZ());
            out.writeInt(d.pier().water());
            out.writeUTF(d.pier().biome());
            out.writeInt(d.pier().cells().size());
            for (Pier.Cell c : d.pier().cells()) {
                out.writeInt(c.x());
                out.writeInt(c.z());
                out.writeByte(c.part().ordinal());
            }
        }
        road.heights().write(out);
        out.writeInt(road.markers().size());
        for (Marker m : road.markers()) {
            out.writeInt(m.x());
            out.writeInt(m.z());
            out.writeInt(m.ground());
            out.writeByte(m.type().ordinal());
            out.writeUTF(m.biome());
            out.writeByte(m.dirX());
            out.writeByte(m.dirZ());
        }
    }

    static Road readRoad(DataInputStream in, Link link, Node village) throws IOException {
        List<Point> points = readList(in, i -> new Point(i.readDouble(), i.readDouble(), i.readInt(), i.readDouble(), Kind.values()[i.readByte()]));
        List<Dock> docks = readList(in, i -> new Dock(i.readDouble(), i.readDouble(), i.readDouble(), i.readDouble(),
            new Pier(i.readInt(), i.readUTF(), readList(i, j -> new Pier.Cell(j.readInt(), j.readInt(), Pier.Part.values()[j.readByte()])))));
        Heights heights = Heights.read(in);
        List<Marker> markers = readList(in, i -> new Marker(i.readInt(), i.readInt(), i.readInt(), Marker.Type.values()[i.readByte()], i.readUTF(), i.readByte(), i.readByte()));
        return new Road(link, village, points, docks, heights, markers);
    }

    static void write(DataOutputStream out, Village village) throws IOException {
        out.writeUTF(village.type());
        out.writeInt(village.chunkX());
        out.writeInt(village.chunkZ());
        write(out, village.bounds());
        out.writeInt(village.pieces().size());
        for (Box box : village.pieces()) {
            write(out, box);
        }
        out.writeInt(village.streetEnds().size());
        for (StreetEnd e : village.streetEnds()) {
            out.writeInt(e.pos().x());
            out.writeInt(e.pos().y());
            out.writeInt(e.pos().z());
            out.writeByte(e.dirX());
            out.writeByte(e.dirZ());
        }
    }

    static Village readVillage(DataInputStream in) throws IOException {
        return new Village(in.readUTF(), in.readInt(), in.readInt(), readBox(in), readList(in, RouteFormat::readBox),
            readList(in, i -> new StreetEnd(new Pos(i.readInt(), i.readInt(), i.readInt()), i.readByte(), i.readByte())));
    }

    private static void write(DataOutputStream out, Box b) throws IOException {
        for (int value : new int[]{b.minX(), b.minY(), b.minZ(), b.maxX(), b.maxY(), b.maxZ()}) {
            out.writeInt(value);
        }
    }

    private static Box readBox(DataInputStream in) throws IOException {
        return new Box(in.readInt(), in.readInt(), in.readInt(), in.readInt(), in.readInt(), in.readInt());
    }
}
