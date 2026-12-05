package prism.builtin.anticheat;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import prism.api.Game;

/**
 * The game's packet objects as wire bytes: each packet writes itself into a buffer (its own
 * writePacketData), and {@link Wire} reads that, the same bytes a recording holds. Chunk packets
 * are read straight from their fields instead (they are big). Used by one thread only.
 */
final class Packets {
    /** Server packets the checks use, by MCP class name -> 1.8.9 packet id. */
    static final Map<String, Integer> SERVER = new HashMap<>();
    /** Your own packets: position, position + look, block place. */
    static final Map<String, Integer> CLIENT = new HashMap<>();

    static {
        String[][] s = {
            {"S01PacketJoinGame", "1"}, {"S04PacketEntityEquipment", "4"}, {"S06PacketUpdateHealth", "6"},
            {"S07PacketRespawn", "7"}, {"S08PacketPlayerPosLook", "8"}, {"S0BPacketAnimation", "11"},
            {"S0CPacketSpawnPlayer", "12"}, {"S0EPacketSpawnObject", "14"}, {"S12PacketEntityVelocity", "18"},
            {"S13PacketDestroyEntities", "19"}, {"S15PacketEntityRelMove", "21"}, {"S16PacketEntityLook", "22"},
            {"S17PacketEntityLookMove", "23"}, {"S18PacketEntityTeleport", "24"}, {"S19PacketEntityHeadLook", "25"},
            {"S19PacketEntityStatus", "26"}, {"S1CPacketEntityMetadata", "28"}, {"S1DPacketEntityEffect", "29"},
            {"S20PacketEntityProperties", "32"}, {"S21PacketChunkData", "33"}, {"S22PacketMultiBlockChange", "34"},
            {"S23PacketBlockChange", "35"}, {"S25PacketBlockBreakAnim", "37"}, {"S26PacketMapChunkBulk", "38"},
            {"S27PacketExplosion", "39"}, {"S38PacketPlayerListItem", "56"}, {"S3EPacketTeams", "62"},
        };
        for (String[] e : s) SERVER.put(e[0], Integer.parseInt(e[1]));
        CLIENT.put("C04PacketPlayerPosition", 4);
        CLIENT.put("C06PacketPlayerPosLook", 6);
        CLIENT.put("C08PacketPlayerBlockPlacement", 8);
    }

    private final Game game;
    private Constructor<?> bufferNew;
    private Method unpooled, readable, getBytes, release, clear;
    /** One buffer, written again for each packet (cleared first), so packets don't each make a new one. */
    private Object buf;
    private Class<?> bufferClass;
    private final Map<Class<?>, Method> writers = new ConcurrentHashMap<>();
    private volatile boolean broken;

    Packets(Game game) { this.game = game; }

    /** Finds the buffer classes once; false when this client doesn't have them. */
    synchronized boolean ready() {
        if (bufferNew != null) return true;
        if (broken) return false;
        try {
            ClassLoader l = game.classLoader();
            Class<?> byteBuf = Class.forName("io.netty.buffer.ByteBuf", false, l);
            unpooled = Class.forName("io.netty.buffer.Unpooled", false, l).getMethod("buffer");
            readable = byteBuf.getMethod("readableBytes");
            getBytes = byteBuf.getMethod("readBytes", byte[].class);
            release = byteBuf.getMethod("release");
            clear = byteBuf.getMethod("clear");
            bufferClass = game.gameClass("net.minecraft.network.PacketBuffer", "em");
            for (Constructor<?> c : bufferClass.getDeclaredConstructors()) {
                Class<?>[] p = c.getParameterTypes();
                if (p.length == 1 && p[0] == byteBuf) bufferNew = c;
            }
            if (bufferNew == null) throw new NoSuchMethodException("PacketBuffer(ByteBuf)");
            bufferNew.setAccessible(true);
            return true;
        } catch (Throwable t) {
            broken = true;
            throw new IllegalStateException("packet buffer not available", t);
        }
    }

    /**
     * The packet's bytes (without its id). A packet that fails part way gives what it wrote
     * before failing (the game's own player spawn packet can't write its entity data back).
     */
    byte[] bytes(Object packet) throws Exception {
        Method w = writers.get(packet.getClass());
        if (w == null) {
            w = game.method(packet.getClass(), "writePacketData", "func_148840_b", "b", bufferClass);
            writers.put(packet.getClass(), w);
        }
        if (buf == null) buf = bufferNew.newInstance(unpooled.invoke(null));
        clear.invoke(buf);
        try {
            w.invoke(packet, buf);
        } catch (InvocationTargetException partial) {
            if (!(partial.getCause() instanceof RuntimeException)) throw partial;
        }
        byte[] out = new byte[(Integer) readable.invoke(buf)];
        getBytes.invoke(buf, (Object) out);
        return out;
    }

    /** Lets the buffer go (the plugin is turning off). */
    void close() {
        Object b = buf;
        buf = null;
        if (b != null) try { release.invoke(b); } catch (Exception ignored) { /* garbage collected anyway */ }
    }

    // ------------------------------------------------------------------ chunks, from their fields

    /** A chunk packet's shape on this client: its fields by type, or null when it isn't 1.8.9's. */
    private static final class Shape {
        Field x, z, data, full;        // S21: two ints, the column, groundUp
        Field xs, zs, columns, sky;    // S26: two int arrays, the columns, sky light
        Field bytes, bitMap;           // the column: its data and which sections it has
    }

    private final Map<Class<?>, Shape> shapes = new ConcurrentHashMap<>();
    private static final Shape NONE = new Shape();

    /**
     * S21 or S26 as {@link Wire} would read them, without copying their data; null when this
     * client's packet doesn't have 1.8.9's fields (then {@link #bytes} is used).
     */
    Wire.Pk chunk(Object packet, int id) throws IllegalAccessException {
        Shape sh = shapes.computeIfAbsent(packet.getClass(), c -> {
            Shape found = id == 0x21 ? single(c) : bulk(c);
            return found != null ? found : NONE;
        });
        if (sh == NONE) return null;
        Wire.Pk p = fields(sh, packet, id);
        if (p != null && checked.add(packet.getClass())) {
            // the first one is also written out the usual way: the fields must say the same
            Wire.Pk w;
            try {
                byte[] b = bytes(packet);
                w = Wire.parse(id, b, 0, b.length, true);
            } catch (Exception e) {
                w = null;
            }
            if (w == null || !same(p, w)) {
                shapes.put(packet.getClass(), NONE);
                return w;
            }
        }
        return p;
    }

    private final java.util.Set<Class<?>> checked = ConcurrentHashMap.newKeySet();

    private static boolean same(Wire.Pk a, Wire.Pk w) {
        if (a.columns == null) {
            return a.chunkX == w.chunkX && a.chunkZ == w.chunkZ && a.groundUp == w.groundUp && a.bitMap == w.bitMap
                    && java.util.Arrays.equals(a.data, w.data);
        }
        if (a.sky != w.sky || !java.util.Arrays.equals(a.xs, w.xs) || !java.util.Arrays.equals(a.zs, w.zs)
                || !java.util.Arrays.equals(a.bitMaps, w.bitMaps)) return false;
        int at = 0;
        for (byte[] c : a.columns) {
            if (at + c.length > w.data.length) return false;
            for (int i = 0; i < c.length; i++) if (c[i] != w.data[at + i]) return false;
            at += c.length;
        }
        return at == w.data.length;
    }

    private static Wire.Pk fields(Shape sh, Object packet, int id) throws IllegalAccessException {
        Wire.Pk p = new Wire.Pk();
        if (id == 0x21) {
            Object col = sh.data.get(packet);
            if (col == null) return null;
            p.name = "map_chunk";
            p.chunkX = sh.x.getInt(packet);
            p.chunkZ = sh.z.getInt(packet);
            p.groundUp = sh.full.getBoolean(packet);
            p.bitMap = sh.bitMap.getInt(col) & 0xffff;
            p.data = (byte[]) sh.bytes.get(col);
            if (p.data == null) return null;
        } else {
            Object[] cols = (Object[]) sh.columns.get(packet);
            int[] xs = (int[]) sh.xs.get(packet), zs = (int[]) sh.zs.get(packet);
            if (cols == null || xs == null || zs == null || xs.length != cols.length || zs.length != cols.length) return null;
            p.name = "map_chunk_bulk";
            p.sky = sh.sky.getBoolean(packet);
            p.xs = xs.clone();
            p.zs = zs.clone();
            p.bitMaps = new int[cols.length];
            p.columns = new byte[cols.length][];
            for (int i = 0; i < cols.length; i++) {
                if (cols[i] == null) return null;
                p.bitMaps[i] = sh.bitMap.getInt(cols[i]) & 0xffff;
                p.columns[i] = (byte[]) sh.bytes.get(cols[i]);
                if (p.columns[i] == null) return null;
            }
        }
        return p;
    }

    private static List<Field> own(Class<?> c) {
        List<Field> out = new ArrayList<>();
        for (Field f : c.getDeclaredFields()) if (!Modifier.isStatic(f.getModifiers())) out.add(f);
        return out;
    }

    /** The column class: one byte[] (its data) and one int (its sections). */
    private static boolean column(Class<?> c, Shape sh) {
        Field bytes = null, bits = null;
        for (Field f : own(c)) {
            if (f.getType() == byte[].class && bytes == null) bytes = f;
            else if (f.getType() == int.class && bits == null) bits = f;
            else return false;
        }
        if (bytes == null || bits == null) return false;
        bytes.setAccessible(true);
        bits.setAccessible(true);
        sh.bytes = bytes;
        sh.bitMap = bits;
        return true;
    }

    private static Shape single(Class<?> c) {
        Shape sh = new Shape();
        List<Field> ints = new ArrayList<>();
        for (Field f : own(c)) {
            if (f.getType() == int.class) ints.add(f);
            else if (f.getType() == boolean.class && sh.full == null) sh.full = f;
            else if (!f.getType().isPrimitive() && !f.getType().isArray() && sh.data == null && column(f.getType(), sh)) sh.data = f;
            else return null;
        }
        if (ints.size() != 2 || sh.full == null || sh.data == null) return null;
        sh.x = ints.get(0);
        sh.z = ints.get(1);
        for (Field f : new Field[] {sh.x, sh.z, sh.full, sh.data}) f.setAccessible(true);
        return sh;
    }

    private static Shape bulk(Class<?> c) {
        Shape sh = new Shape();
        List<Field> arrays = new ArrayList<>();
        for (Field f : own(c)) {
            if (f.getType() == int[].class) arrays.add(f);
            else if (f.getType() == boolean.class && sh.sky == null) sh.sky = f;
            else if (f.getType().isArray() && !f.getType().getComponentType().isPrimitive() && sh.columns == null
                    && column(f.getType().getComponentType(), sh)) sh.columns = f;
            else return null;
        }
        if (arrays.size() != 2 || sh.sky == null || sh.columns == null) return null;
        sh.xs = arrays.get(0);
        sh.zs = arrays.get(1);
        for (Field f : new Field[] {sh.xs, sh.zs, sh.sky, sh.columns}) f.setAccessible(true);
        return sh;
    }
}
