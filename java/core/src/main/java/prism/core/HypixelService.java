package prism.core;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import prism.api.Game;
import prism.api.Logger;
import prism.api.Network;
import prism.api.event.ConnectEvent;
import prism.api.event.DisconnectEvent;
import prism.api.event.LocationEvent;
import prism.api.event.PacketReceiveEvent;
import prism.api.hypixel.Hypixel;
import prism.api.hypixel.Location;
import prism.api.hypixel.Party;

/**
 * Hypixel's Mod API (github.com/HypixelDev/ModAPI) over plugin channels: on {@code hypixel:hello}
 * Prism subscribes to {@code hyevent:location}, and asks {@code hypixel:party_info} when a plugin
 * wants the party. Every answer starts with a success flag, then the packet's version.
 */
final class HypixelService implements Hypixel {
    static final String HELLO = "hypixel:hello", REGISTER = "hypixel:register", PARTY = "hypixel:party_info",
            LOCATION = "hyevent:location";
    private static final int LOCATION_VERSION = 1, PARTY_VERSION = 2, REGISTER_VERSION = 1;

    private final Game game;
    private final Network network;
    private final Bus bus;
    private final Logger log;
    private volatile boolean connected;
    private volatile Location location;
    private final List<CompletableFuture<Party>> waiting = new ArrayList<>();
    /** The last answer: plugins asking within a few seconds of it share it (Hypixel limits how often it's asked). */
    private volatile Party lastParty;
    private volatile long lastPartyAt;
    private static final long PARTY_FRESH = 3000;
    private Class<?> s3f, c17, buffer;
    private Field s3fChannel, s3fData;
    private Constructor<?> c17New, bufferNew;
    private boolean broken;

    HypixelService(Game game, Network network, Bus bus, Logger log) {
        this.game = game;
        this.network = network;
        this.bus = bus;
        this.log = log;
        Bus.Owned own = bus.owned("prism");
        own.on(PacketReceiveEvent.class, e -> {
            if ("S3FPacketCustomPayload".equals(e.name())) received(e.packet());
        });
        own.on(ConnectEvent.class, e -> {
            location = null;
            connected = false;
            lastParty = null;   // another account may connect next
            if (onHypixel(e.address())) announce();
        });
        own.on(DisconnectEvent.class, e -> {
            location = null;
            connected = false;
            lastParty = null;   // another account may connect next
            failWaiting("disconnected");
        });
        // loaded mid-game: Hypixel already sent its hello
        if (network.connected() && onHypixel(network.serverAddress())) {
            announce();
            subscribe();
        }
    }

    static boolean onHypixel(String address) {
        if (address == null) return false;
        String host = address.toLowerCase(java.util.Locale.ROOT);
        int colon = host.lastIndexOf(':');
        if (colon > 0) host = host.substring(0, colon);
        if (host.endsWith(".")) host = host.substring(0, host.length() - 1);   // "mc.hypixel.net." is the same server
        return host.equals("hypixel.net") || host.endsWith(".hypixel.net") || host.endsWith(".hypixel.net.cn");
    }

    @Override public boolean connected() { return connected; }

    @Override public Location location() { return location; }

    @Override
    public CompletableFuture<Party> party() {
        CompletableFuture<Party> f = new CompletableFuture<>();
        if (!network.connected() || !onHypixel(network.serverAddress())) {
            f.completeExceptionally(new IllegalStateException("not on Hypixel"));
            return f;
        }
        Party last = lastParty;
        if (last != null && System.currentTimeMillis() - lastPartyAt < PARTY_FRESH) {
            f.complete(last);
            return f;
        }
        synchronized (waiting) {
            boolean asking = !waiting.isEmpty();
            waiting.add(f);
            if (asking) {   // one question at a time (Hypixel limits it): this one gets the same answer
                Tasks.schedule(() -> fail(f, "no answer"), 5, TimeUnit.SECONDS);
                return f;
            }
        }
        ByteBuf out = Unpooled.buffer();
        varInt(out, PARTY_VERSION);
        if (!send(PARTY, out)) {
            fail(f, "couldn't ask");
            return f;
        }
        Tasks.schedule(() -> fail(f, "no answer"), 5, TimeUnit.SECONDS);
        return f;
    }

    private void fail(CompletableFuture<Party> f, String why) {
        synchronized (waiting) {
            waiting.remove(f);
        }
        f.completeExceptionally(new TimeoutException(why));
    }

    private void failWaiting(String why) {
        List<CompletableFuture<Party>> all;
        synchronized (waiting) {
            all = new ArrayList<>(waiting);
            waiting.clear();
        }
        for (CompletableFuture<Party> f : all) f.completeExceptionally(new IllegalStateException(why));
    }

    // ------------------------------------------------------------------ packets

    /** Tells the server which channels Prism listens on (servers only send on registered ones). */
    private void announce() {
        String list = HELLO + "\0" + PARTY + "\0" + LOCATION;
        ByteBuf out = Unpooled.buffer();
        out.writeBytes(list.getBytes(StandardCharsets.UTF_8));
        send("REGISTER", out);
    }

    private void subscribe() {
        ByteBuf out = Unpooled.buffer();
        varInt(out, REGISTER_VERSION);
        varInt(out, 1);
        string(out, LOCATION);
        varInt(out, LOCATION_VERSION);
        send(REGISTER, out);
    }

    private void received(Object packet) {
        if (!resolve()) return;
        String channel;
        ByteBuf data;
        try {
            channel = (String) s3fChannel.get(packet);
            if (channel == null || !(channel.startsWith("hypixel:") || channel.startsWith("hyevent:"))) return;
            data = ((ByteBuf) s3fData.get(packet)).duplicate();   // the game reads it after us
        } catch (Throwable t) {
            log.error("can't read a plugin channel packet", t);
            return;
        }
        try {
            switch (channel) {
                case HELLO:
                    connected = true;
                    subscribe();
                    break;
                case LOCATION:
                    if (!data.readBoolean() || varInt(data) != LOCATION_VERSION) return;
                    Location l = new Location(string(data), optional(data), optional(data), optional(data), optional(data));
                    connected = true;
                    log.info("location " + l);
                    // through the game's own task queue, so it stays in order with the chat packets around it
                    ClientThread.run(() -> {
                        location = l;
                        bus.post(new LocationEvent(l));
                    });
                    break;
                case PARTY:
                    Party p = data.readBoolean() && varInt(data) == PARTY_VERSION ? party(data) : null;
                    if (p != null) {
                        lastParty = p;
                        lastPartyAt = System.currentTimeMillis();
                    }
                    List<CompletableFuture<Party>> all;
                    synchronized (waiting) {
                        all = new ArrayList<>(waiting);
                        waiting.clear();
                    }
                    for (CompletableFuture<Party> f : all) {
                        if (p != null) f.complete(p);
                        else f.completeExceptionally(new IllegalStateException("Hypixel refused"));
                    }
                    break;
                default:
                    break;
            }
        } catch (Throwable t) {
            log.warn("bad " + channel + " packet: " + t);
        }
    }

    private static Party party(ByteBuf in) {
        Map<UUID, Party.Role> members = new LinkedHashMap<>();
        boolean inParty = in.readBoolean();
        if (inParty) {
            int n = varInt(in);
            if (n < 0 || n > 200) throw new IllegalArgumentException("party of " + n);
            for (int i = 0; i < n; i++) {
                UUID id = new UUID(in.readLong(), in.readLong());
                int role = varInt(in);
                members.put(id, role == 0 ? Party.Role.LEADER : role == 1 ? Party.Role.MOD : Party.Role.MEMBER);
            }
        }
        return new Party(inParty, members);
    }

    private boolean send(String channel, ByteBuf data) {
        if (!resolve()) return false;
        try {
            Object buf = bufferNew.newInstance(data);
            network.send(c17New.newInstance(channel, buf));
            return true;
        } catch (Throwable t) {
            log.error("can't send on " + channel, t);
            return false;
        }
    }

    /** Finds the packet classes by type, not by member names (the same on every client). */
    private synchronized boolean resolve() {
        if (s3fChannel != null) return true;
        if (broken) return false;
        try {
            s3f = game.gameClass("net.minecraft.network.play.server.S3FPacketCustomPayload", "gg");
            c17 = game.gameClass("net.minecraft.network.play.client.C17PacketCustomPayload", "im");
            buffer = game.gameClass("net.minecraft.network.PacketBuffer", "em");
            for (Field f : s3f.getDeclaredFields()) {
                if (f.getType() == String.class) s3fChannel = f;
                else if (ByteBuf.class.isAssignableFrom(f.getType())) s3fData = f;
            }
            for (Constructor<?> c : c17.getDeclaredConstructors()) {
                Class<?>[] p = c.getParameterTypes();
                if (p.length == 2 && p[0] == String.class && p[1] == buffer) c17New = c;
            }
            for (Constructor<?> c : buffer.getDeclaredConstructors()) {
                Class<?>[] p = c.getParameterTypes();
                if (p.length == 1 && p[0] == ByteBuf.class) bufferNew = c;
            }
            if (s3fChannel == null || s3fData == null || c17New == null || bufferNew == null) {
                throw new IllegalStateException("custom payload members not found");
            }
            s3fChannel.setAccessible(true);
            s3fData.setAccessible(true);
            c17New.setAccessible(true);
            bufferNew.setAccessible(true);
            return true;
        } catch (Throwable t) {
            broken = true;
            s3fChannel = null;
            log.error("Hypixel Mod API not available", t);
            return false;
        }
    }

    // ------------------------------------------------------------------ Minecraft's wire types

    static int varInt(ByteBuf in) {
        int value = 0;
        for (int i = 0; i < 5; i++) {
            byte b = in.readByte();
            value |= (b & 0x7F) << (7 * i);
            if ((b & 0x80) == 0) return value;
        }
        throw new IllegalArgumentException("VarInt too big");
    }

    static void varInt(ByteBuf out, int value) {
        while ((value & ~0x7F) != 0) {
            out.writeByte((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        out.writeByte(value);
    }

    static String string(ByteBuf in) {
        int n = varInt(in);
        if (n < 0 || n > 32767 * 4) throw new IllegalArgumentException("string of " + n);
        byte[] b = new byte[n];
        in.readBytes(b);
        return new String(b, StandardCharsets.UTF_8);
    }

    static void string(ByteBuf out, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        varInt(out, b.length);
        out.writeBytes(b);
    }

    private static String optional(ByteBuf in) {
        return in.readBoolean() ? string(in) : null;
    }
}
