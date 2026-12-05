package prism.core.net;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.util.AttributeKey;

import prism.api.Logger;
import prism.api.Network;
import prism.api.event.ConnectEvent;

/**
 * Puts a {@link PacketHandler} into every client connection: the one already open when Prism
 * starts, and each new one (through a hook on NetworkManager.channelActive). Removes them on stop.
 * A connection becomes the current one (and raises ConnectEvent) when it reaches the PLAY state.
 */
public final class Connections implements Network {
    public interface Poster {
        <E> E post(E event);

        /** Whether anyone listens for this event type (packets build none for nobody). */
        default boolean listens(Class<?> type) { return true; }
    }

    static final String NAME = "prism_packets";

    private final Poster bus;
    private final Logger log;
    private final Map<Channel, PacketHandler> handlers = new ConcurrentHashMap<>();
    private volatile ChannelHandlerContext current;
    private volatile PacketHandler currentHandler;
    private volatile boolean stopped;

    /** The client's names for the classes found by type (vanilla's are obfuscated). */
    private final String netHandlerName, managerName, directionName;

    public Connections(Poster bus, Logger log, String mappings) {
        this.netHandlerName = prism.core.game.Remap.simple(mappings, "NetHandlerPlayClient");
        this.managerName = prism.core.game.Remap.simple(mappings, "NetworkManager");
        this.directionName = prism.core.game.Remap.simple(mappings, "EnumPacketDirection");
        this.bus = bus;
        this.log = log;
    }

    <E> E post(E event) { return bus.post(event); }

    boolean listens(Class<?> type) { return bus.listens(type); }

    /** From the hook: NetworkManager.channelActive(ctx) is starting. */
    public void onChannelActive(Object networkManager, Object ctx) {
        if (stopped || !(ctx instanceof ChannelHandlerContext)) return;
        if (!isClientSide(networkManager)) return;   // singleplayer also has the server's side
        attach(((ChannelHandlerContext) ctx).channel(), networkManager);
    }

    /** The connection that's open right now (Prism injected while in a game). */
    public void attachCurrent(Object minecraft) {
        try {
            Object netHandler = call(minecraft, netHandlerName);
            Object manager = netHandler == null ? null : call(netHandler, managerName);
            if (manager == null || !isClientSide(manager)) return;
            for (Field f : allFields(manager.getClass())) {
                if (Channel.class.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    Channel ch = (Channel) f.get(manager);
                    if (ch != null && ch.isActive()) attach(ch, manager);
                    return;
                }
            }
        } catch (Throwable t) {
            log.error("can't attach to the open connection", t);
        }
    }

    private void attach(Channel ch, Object manager) {
        if (handlers.containsKey(ch) || ch.pipeline().get("packet_handler") == null) return;
        String address = format(ch.remoteAddress());
        PacketHandler h = new PacketHandler(this, address, stateKey(manager));
        try {
            ch.pipeline().addBefore("packet_handler", NAME, h);
        } catch (Throwable t) {
            log.error("can't add the packet handler", t);
            return;
        }
        handlers.put(ch, h);
        if (stopped) removeLater(ch, h);   // stop() ran while this was being added
    }

    private void removeLater(Channel ch, PacketHandler h) {
        h.removed = true;
        handlers.remove(ch);
        ch.eventLoop().execute(() -> {
            if (ch.pipeline().get(NAME) == h) ch.pipeline().remove(NAME);
        });
    }

    /** The connection reached PLAY: it's now the game's connection. */
    void joined(PacketHandler h, ChannelHandlerContext ctx) {
        current = ctx;
        currentHandler = h;
        log.info("connected to " + h.address);
        bus.post(new ConnectEvent(h.address));
    }

    void closed(PacketHandler h) {
        handlers.values().remove(h);
        if (currentHandler == h) {
            current = null;
            currentHandler = null;
        }
        if (h.inGame) log.info("disconnected from " + h.address);
    }

    /** Takes every handler out of its pipeline (waits up to a second each). */
    public void stop() {
        stopped = true;
        for (Map.Entry<Channel, PacketHandler> e : handlers.entrySet()) {
            Channel ch = e.getKey();
            PacketHandler h = e.getValue();
            h.removed = true;
            try {
                ch.eventLoop().submit(() -> {
                    if (ch.pipeline().get(NAME) != null) ch.pipeline().remove(NAME);
                }).await(1, TimeUnit.SECONDS);
            } catch (Throwable t) {
                log.warn("couldn't remove the packet handler: " + t);
            }
        }
        handlers.clear();
        current = null;
        currentHandler = null;
    }

    // ------------------------------------------------------------------ Network

    @Override
    public boolean connected() {
        ChannelHandlerContext c = current;
        return c != null && c.channel().isActive();
    }

    @Override
    public String serverAddress() {
        PacketHandler h = currentHandler;
        return h == null ? null : h.address;
    }

    @Override
    public void send(Object packet) {
        ChannelHandlerContext c = current;
        if (c == null) throw new IllegalStateException("not connected");
        c.writeAndFlush(packet);   // starts below our handler: no PacketSendEvent
    }

    @Override
    public void receive(Object packet) {
        ChannelHandlerContext c = current;
        if (c == null) throw new IllegalStateException("not connected");
        c.executor().execute(() -> c.fireChannelRead(packet));   // goes straight to the game
    }

    // ------------------------------------------------------------------ helpers

    private static volatile AttributeKey<?> stateKey;
    private static volatile boolean stateKeySearched;

    /**
     * NetworkManager's static AttributeKey holding the connection state (named "protocol" in
     * Minecraft), found by type so it works with any mappings.
     */
    private static AttributeKey<?> stateKey(Object manager) {
        if (stateKeySearched) return stateKey;
        try {
            for (Field f : allFields(manager.getClass())) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())
                        && AttributeKey.class.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    AttributeKey<?> k = (AttributeKey<?>) f.get(null);
                    if (stateKey == null || "protocol".equals(String.valueOf(k))) stateKey = k;
                }
            }
        } catch (Throwable ignored) {
        }
        stateKeySearched = true;
        return stateKey;
    }

    /** The client's NetworkManager has direction CLIENTBOUND (it receives clientbound packets). */
    private boolean isClientSide(Object manager) {
        try {
            for (Field f : allFields(manager.getClass())) {
                if (f.getType().isEnum() && f.getType().getSimpleName().equals(directionName)) {
                    f.setAccessible(true);
                    Object v = f.get(manager);
                    return v != null && ((Enum<?>) v).name().equals("CLIENTBOUND");
                }
            }
        } catch (Throwable ignored) {
        }
        return true;   // no direction field: assume it's the client's
    }

    /** Calls the no-argument method of `target` whose return type has this simple name. */
    private static Object call(Object target, String returnSimpleName) throws Exception {
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getParameterCount() == 0 && m.getReturnType().getSimpleName().equals(returnSimpleName)) {
                    m.setAccessible(true);
                    return m.invoke(target);
                }
            }
        }
        return null;
    }

    private static java.util.List<Field> allFields(Class<?> c) {
        java.util.List<Field> out = new java.util.ArrayList<>();
        for (; c != null; c = c.getSuperclass()) java.util.Collections.addAll(out, c.getDeclaredFields());
        return out;
    }

    private static String format(SocketAddress a) {
        if (a instanceof InetSocketAddress) {
            InetSocketAddress i = (InetSocketAddress) a;
            return i.getHostString() + ":" + i.getPort();
        }
        return String.valueOf(a);
    }
}
