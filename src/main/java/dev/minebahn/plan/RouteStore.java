package dev.minebahn.plan;

import dev.minebahn.plan.VillageGraph.Link;
import dev.minebahn.plan.VillageGraph.Node;
import dev.minebahn.terrain.TerrainOracle.Village;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.zip.CRC32;

/**
 * Keeps finished plans on disk, so they are not worked out again after a restart. Only saves time: a plan that is
 * missing or damaged is made again and comes out the same (decision D9). Thread safe.
 *
 * <p>The file starts with a header, followed by one record for every plan in the order they were made. A record is its
 * length, a checksum, and then the key and the plan. A file with another header belongs to other settings and is replaced.
 */
public final class RouteStore implements AutoCloseable {

    /** Remembers nothing. */
    public static final RouteStore NONE = new RouteStore((what, why) -> {});

    private static final int MAGIC = 0x4D425231;
    /** Longer records are taken for damage. */
    private static final int MAX_RECORD = 1 << 24;

    private enum Kind { VILLAGE, ROAD, DOCK_ROAD }

    private record Key(Kind kind, Node a, Node b) {}

    private record Place(long at, int length) {}

    private interface Reader<T> {
        T read(DataInputStream in) throws IOException;
    }

    private interface Writer<T> {
        void write(DataOutputStream out, T value) throws IOException;
    }

    private final Map<Key, Place> places = new HashMap<>();
    private final BiConsumer<String, Throwable> onFailure;
    /** Null when there is no file, or no longer. */
    private RandomAccessFile file;
    private int loaded;

    private RouteStore(BiConsumer<String, Throwable> onFailure) {
        this.onFailure = onFailure;
    }

    /**
     * @param fingerprint everything the plans depend on; stored plans for anything else are thrown away
     * @param onFailure   told once if the file cannot be used; planning goes on without it
     */
    public static RouteStore open(Path path, String fingerprint, BiConsumer<String, Throwable> onFailure) {
        RouteStore store = new RouteStore(onFailure);
        try {
            Files.createDirectories(path.getParent());
            store.file = new RandomAccessFile(path.toFile(), "rw");
            store.scan(fingerprint);
        } catch (IOException e) {
            store.giveUp("Could not open the stored routes in " + path, e);
        }
        return store;
    }

    private void scan(String fingerprint) throws IOException {
        long length = file.length(), at = 0;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(MAGIC);
            out.writeUTF(fingerprint);
        }
        byte[] header = bytes.toByteArray(), found = new byte[header.length];
        if (length >= header.length) {
            file.readFully(found);
        }
        if (!java.util.Arrays.equals(header, found)) {
            file.setLength(0);
            file.write(header);
            return;
        }
        at = header.length;
        // Only the keys are read here. The server may have stopped in the middle of the last record.
        byte[] start = new byte[8 + KEY_LENGTH];
        while (at + start.length <= length) {
            file.seek(at);
            file.readFully(start);
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(start));
            int size = in.readInt();
            in.readInt();
            Key key = readKey(in);
            if (key == null || size < KEY_LENGTH || size > MAX_RECORD || at + 8 + size > length) {
                break;
            }
            places.put(key, new Place(at + 8, size));
            at += 8 + size;
        }
        file.setLength(at);
    }

    Optional<Road> road(Link link, Supplier<Optional<Road>> plan) {
        return get(new Key(Kind.ROAD, link.a(), link.b()), plan, in -> optionalRoad(in, link, null), RouteStore::write);
    }

    Optional<Road> dockRoad(Node village, Supplier<Optional<Road>> plan) {
        return get(new Key(Kind.DOCK_ROAD, village, village), plan, in -> optionalRoad(in, null, village), RouteStore::write);
    }

    Village village(Node village, Supplier<Village> compute) {
        return get(new Key(Kind.VILLAGE, village, village), compute, RouteFormat::readVillage, RouteFormat::write);
    }

    private static Optional<Road> optionalRoad(DataInputStream in, Link link, Node village) throws IOException {
        return in.readBoolean() ? Optional.of(RouteFormat.readRoad(in, link, village)) : Optional.empty();
    }

    private static void write(DataOutputStream out, Optional<Road> road) throws IOException {
        out.writeBoolean(road.isPresent());
        if (road.isPresent()) {
            RouteFormat.write(out, road.get());
        }
    }

    private <T> T get(Key key, Supplier<T> compute, Reader<T> reader, Writer<T> writer) {
        byte[] bytes = read(key);
        if (bytes != null) {
            try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes))) {
                readKey(in);
                return reader.read(in);
            } catch (IOException | RuntimeException e) {
                forget(key);
            }
        }
        T value = compute.get();
        if (isOpen()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
            try (DataOutputStream data = new DataOutputStream(out)) {
                writeKey(data, key);
                writer.write(data, value);
            } catch (IOException e) {
                throw new IllegalStateException(e); // does not happen in memory
            }
            append(key, out.toByteArray());
        }
        return value;
    }

    /** The bytes of a record, or null if there is none or it is damaged. */
    private synchronized byte[] read(Key key) {
        Place place = places.get(key);
        if (file == null || place == null) {
            return null;
        }
        try {
            file.seek(place.at - 4);
            int checksum = file.readInt();
            byte[] bytes = new byte[place.length];
            file.readFully(bytes);
            if (checksum != checksum(bytes)) {
                places.remove(key);
                return null;
            }
            loaded++;
            return bytes;
        } catch (IOException e) {
            giveUp("Could not read the stored routes", e);
            return null;
        }
    }

    private synchronized void append(Key key, byte[] bytes) {
        if (file == null || places.containsKey(key) || bytes.length > MAX_RECORD) {
            return;
        }
        try {
            long at = file.length();
            ByteArrayOutputStream record = new ByteArrayOutputStream(bytes.length + 8);
            DataOutputStream out = new DataOutputStream(record);
            out.writeInt(bytes.length);
            out.writeInt(checksum(bytes));
            out.write(bytes);
            file.seek(at);
            file.write(record.toByteArray());
            places.put(key, new Place(at + 8, bytes.length));
        } catch (IOException e) {
            giveUp("Could not store a route", e);
        }
    }

    private synchronized void forget(Key key) {
        places.remove(key);
    }

    private synchronized boolean isOpen() {
        return file != null;
    }

    private synchronized void giveUp(String what, Throwable why) {
        close();
        onFailure.accept(what + "; routes are planned again after every start until this is solved", why);
    }

    /** Planning may go on after this, without storing anything. */
    @Override
    public synchronized void close() {
        if (file != null) {
            try {
                file.close();
            } catch (IOException ignored) {
                // Every record was written completely, or is recognised as damaged.
            }
            file = null;
        }
    }

    /** @param routes stored plans, @param loaded how many were read since the start, @param bytes size of the file */
    public record Stats(int routes, int loaded, long bytes) {}

    public synchronized Stats stats() {
        try {
            return new Stats((int) places.keySet().stream().filter(k -> k.kind != Kind.VILLAGE).count(), loaded, file == null ? 0 : file.length());
        } catch (IOException e) {
            return new Stats(places.size(), loaded, 0);
        }
    }

    private static final int KEY_LENGTH = 1 + 4 * 4;

    private static void writeKey(DataOutputStream out, Key key) throws IOException {
        out.writeByte(key.kind.ordinal());
        out.writeInt(key.a.x());
        out.writeInt(key.a.z());
        out.writeInt(key.b.x());
        out.writeInt(key.b.z());
    }

    private static Key readKey(DataInputStream in) throws IOException {
        int kind = in.readByte();
        Node a = new Node(in.readInt(), in.readInt()), b = new Node(in.readInt(), in.readInt());
        return kind < 0 || kind >= Kind.values().length ? null : new Key(Kind.values()[kind], a, b);
    }

    private static int checksum(byte[] bytes) {
        CRC32 crc = new CRC32();
        crc.update(bytes);
        return (int) crc.getValue();
    }
}
