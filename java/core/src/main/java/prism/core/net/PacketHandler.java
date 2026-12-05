package prism.core.net;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.util.AttributeKey;

import prism.api.event.DisconnectEvent;
import prism.api.event.PacketReceiveEvent;
import prism.api.event.PacketSendEvent;

/**
 * Sits in the game's Netty pipeline just before Minecraft's "packet_handler", where packets are
 * already decoded objects in both directions.
 *
 * <p>Only a connection that reaches the PLAY state counts. Server list pings (STATUS) and the
 * login phase are passed through without events, so plugins see joins, not pings.
 */
final class PacketHandler extends ChannelDuplexHandler {
    private final Connections owner;
    final String address;
    /** Minecraft's connection state attribute ("protocol"); null if not found: then any state counts. */
    private final AttributeKey<?> stateKey;
    volatile boolean removed;
    volatile boolean inGame;

    PacketHandler(Connections owner, String address, AttributeKey<?> stateKey) {
        this.owner = owner;
        this.address = address;
        this.stateKey = stateKey;
    }

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) {
        inGame(ctx);   // already playing when Prism attaches to an open connection
    }

    /** True once the connection is in PLAY. The first time, tells the owner (connect event). */
    private boolean inGame(ChannelHandlerContext ctx) {
        if (inGame) return true;
        if (stateKey != null) {
            Object state = ctx.channel().attr(stateKey).get();
            if (!(state instanceof Enum) || !((Enum<?>) state).name().equals("PLAY")) return false;
        }
        inGame = true;
        owner.joined(this, ctx);
        return true;
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
        if (removed || msg instanceof ByteBuf || !inGame(ctx) || !owner.listens(PacketReceiveEvent.class)) {
            ctx.fireChannelRead(msg);
            return;
        }
        PacketReceiveEvent e = owner.post(new PacketReceiveEvent(msg, prism.core.game.Remap::packetName));
        if (!e.isCancelled()) ctx.fireChannelRead(e.packet());
    }

    @Override
    public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
        if (removed || msg instanceof ByteBuf || !inGame(ctx) || !owner.listens(PacketSendEvent.class)) {
            ctx.write(msg, promise);
            return;
        }
        PacketSendEvent e = owner.post(new PacketSendEvent(msg, prism.core.game.Remap::packetName));
        if (e.isCancelled()) promise.setSuccess();
        else ctx.write(e.packet(), promise);
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        if (!removed) {
            owner.closed(this);
            if (inGame) owner.post(new DisconnectEvent(address));
        }
        ctx.fireChannelInactive();
    }
}
