package prism.builtin.anticheat;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import prism.api.Game;

/**
 * The game's packet objects as wire bytes: each packet writes itself into a buffer (its own
 * writePacketData), and {@link Wire} reads that, the same bytes a recording holds.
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
    private Method unpooled, readable, getBytes, release;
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
        Object buf = bufferNew.newInstance(unpooled.invoke(null));
        try {
            try {
                w.invoke(packet, buf);
            } catch (InvocationTargetException partial) {
                if (!(partial.getCause() instanceof RuntimeException)) throw partial;
            }
            byte[] out = new byte[(Integer) readable.invoke(buf)];
            getBytes.invoke(buf, (Object) out);
            return out;
        } finally {
            try { release.invoke(buf); } catch (Exception ignored) { /* garbage collected anyway */ }
        }
    }
}
