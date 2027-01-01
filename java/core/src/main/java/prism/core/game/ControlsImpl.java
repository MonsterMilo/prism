package prism.core.game;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import prism.api.Logger;
import prism.api.event.PacketReceiveEvent;
import prism.api.game.Controls;
import prism.api.game.Entity;
import prism.api.game.Item;
import prism.api.screen.ServerMenu;

/**
 * {@link Controls}: the player's own actions done the way the game does them, and server menus kept
 * off the screen.
 *
 * <ul>
 * <li>A turn moves the camera a little every frame and tick (rotationYaw and prevRotationYaw together, as
 * the mouse does), eased in and out. It finishes once the game has sent the server the new look (a
 * C05/C06 after the turn ended), or after a few ticks if none is seen.</li>
 * <li>Using, right-clicking and left-clicking call PlayerControllerMP like the game's own mouse code, so
 * the same packets go out in the same order.</li>
 * <li>A menu taken off the screen: its S2DPacketOpenWindow never reaches the game; its items come from
 * S30/S2F (hidden from the game too), clicks go out as C0EPacketClickWindow with the item the server last sent for that slot,
 * and a refused click (S32 not accepted) is confirmed so the next one counts. Its S2E is hidden too,
 * since the game would close whatever screen is open on any S2E.</li>
 * </ul>
 * The client-thread methods are called from the hooks (tick, frame) and plugins; the packet methods run
 * on the network thread.
 */
public final class ControlsImpl {
    /** Ticks a finished turn waits for the game to send its look before it counts as sent anyway. */
    private static final int SEND_WAIT_TICKS = 3;

    private final Mapped m;
    private final Supplier<Object> minecraft;
    private final Consumer<Runnable> onClient;
    private final Consumer<Object> send;
    private final Function<Object, Item> items;
    private final Function<Consumer<String>, Runnable> watchSends;
    private final Runnable checkThread;
    private volatile Runnable slotChanged = () -> {};
    private final Logger log;

    /**
     * @param onClient    runs a task on the client thread
     * @param send        sends a packet to the server (no PacketSendEvent)
     * @param items       an ItemStack as a plugin's {@link Item}
     * @param watchSends  calls the consumer with each sent packet's name until the returned Runnable is run
     * @param checkThread throws when called off the client thread
     */
    public ControlsImpl(String mappings, ClassLoader loader, Supplier<Object> minecraft, Consumer<Runnable> onClient,
            Consumer<Object> send, Function<Object, Item> items, Function<Consumer<String>, Runnable> watchSends,
            Runnable checkThread, Logger log) {
        this.m = new Mapped(mappings, loader);
        this.minecraft = minecraft;
        this.onClient = onClient;
        this.send = send;
        this.items = items;
        this.watchSends = watchSends;
        this.checkThread = checkThread;
        this.log = log;
    }

    /** {@code r} runs after {@link #selectSlot} changed the held slot. */
    public void slotChanged(Runnable r) { slotChanged = r; }

    /** One plugin's controls; {@link #release} stops what it started. */
    public Controls forOwner(Object owner) { return new Owned(owner); }

    /** Stops the owner's turn, drops its menu ask and closes its menu. */
    public void release(Object owner) {
        Turn t = turn;
        if (t != null && t.owner == owner) end(false);
        Take take = pending.get();
        if (take != null && take.owner == owner) pending.compareAndSet(take, null);
        Menu menu = open.get();
        if (menu != null && menu.owner == owner) menu.close();
    }

    // ------------------------------------------------------------------ turning

    private static final class Turn {
        final Object owner, player;
        final CompletableFuture<Boolean> done = new CompletableFuture<>();
        final float yaw, pitch;   // how far to go
        final long start;
        final int ms;
        float doneYaw, donePitch; // how far it's gone
        boolean arrived;
        int waited;
        volatile boolean sent;
        Runnable unwatch;

        Turn(Object owner, Object player, float yaw, float pitch, int ms) {
            this.owner = owner;
            this.player = player;
            this.yaw = yaw;
            this.pitch = pitch;
            this.ms = Math.max(0, ms);
            this.start = System.nanoTime();
        }
    }

    private Turn turn;   // client thread only

    CompletableFuture<Boolean> turn(Object owner, float yaw, float pitch, int ms) {
        checkThread.run();
        end(false);
        Object p = player();
        if (p == null) return CompletableFuture.completedFuture(false);
        float nowYaw = (Float) m.get("Entity#rotationYaw", p), nowPitch = (Float) m.get("Entity#rotationPitch", p);
        float dy = wrap(yaw - nowYaw);
        float dp = clampPitch(pitch) - nowPitch;
        Turn t = new Turn(owner, p, dy, dp, ms);
        turn = t;
        step();   // a 0 ms turn is there at once
        return t.done;
    }

    /** Each frame: moves the camera along. */
    public void frame() {
        if (turn != null) step();
    }

    /** Each tick: moves along (for frames without an overlay, like F1) and finishes a turn whose look was sent. */
    public void tick() {
        Turn t = turn;
        if (t == null) return;
        step();
        t = turn;
        if (t == null || !t.arrived) return;
        if (t.sent || ++t.waited > SEND_WAIT_TICKS) end(true);
    }

    private void step() {
        Turn t = turn;
        if (t == null) return;
        try {
            Object p = player();
            if (p != t.player) {   // a new world or respawn
                end(false);
                return;
            }
            if (t.arrived) return;
            double f = t.ms == 0 ? 1 : Math.min(1, (System.nanoTime() - t.start) / 1e6 / t.ms);
            double e = f * f * f * (10 + f * (-15 + 6 * f));   // minimum jerk: starts and stops smoothly
            float ty = (float) (t.yaw * e), tp = (float) (t.pitch * e);
            rotate(p, ty - t.doneYaw, tp - t.donePitch);
            t.doneYaw = ty;
            t.donePitch = tp;
            if (f >= 1) {
                t.arrived = true;
                Turn me = t;
                t.unwatch = watchSends.apply(name -> {
                    if ("C05PacketPlayerLook".equals(name) || "C06PacketPlayerPosLook".equals(name)) me.sent = true;
                });
            }
        } catch (RuntimeException ex) {
            log.error("turning failed", ex);
            end(false);
        }
    }

    /** Like Entity.setAngles (the mouse): both this tick's and last tick's angles, pitch kept within ±90. */
    private void rotate(Object p, float dy, float dp) {
        if (dy == 0 && dp == 0) return;
        float pitch = (Float) m.get("Entity#rotationPitch", p), prevPitch = (Float) m.get("Entity#prevRotationPitch", p);
        m.set("Entity#rotationYaw", p, (Float) m.get("Entity#rotationYaw", p) + dy);
        m.set("Entity#prevRotationYaw", p, (Float) m.get("Entity#prevRotationYaw", p) + dy);
        m.set("Entity#rotationPitch", p, clampPitch(pitch + dp));
        m.set("Entity#prevRotationPitch", p, clampPitch(prevPitch + dp));
    }

    private void end(boolean arrived) {
        Turn t = turn;
        if (t == null) return;
        turn = null;
        if (t.unwatch != null) {
            try {
                t.unwatch.run();
            } catch (RuntimeException ignored) {
            }
        }
        t.done.complete(arrived);
    }

    static float wrap(float degrees) {
        float d = degrees % 360f;
        if (d >= 180f) d -= 360f;
        if (d < -180f) d += 360f;
        return d;
    }

    private static float clampPitch(float p) { return Math.max(-90f, Math.min(90f, p)); }

    // ------------------------------------------------------------------ acting

    boolean selectSlot(int slot) {
        checkThread.run();
        if (slot < 0 || slot > 8) throw new IllegalArgumentException("slot " + slot + " (0 to 8)");
        Object p = player();
        if (p == null) return false;
        m.set("InventoryPlayer#currentItem", m.get("EntityPlayer#inventory", p), slot);
        slotChanged.run();
        return true;   // the game tells the server on its next tick, as with the number keys
    }

    /** Minecraft.rightClickMouse at the air: PlayerControllerMP.sendUseItem with the held item. */
    boolean useItem() {
        checkThread.run();
        Object mc = minecraft.get(), p = player();
        Object world = m.get("Minecraft#theWorld", mc), held = m.call("EntityLivingBase#getHeldItem", p);
        if (p == null || world == null || held == null) return false;
        // sendUseItem's answer is whether the stack changed (food eaten, a bucket filled), not whether it
        // was used: for a stick it's false although the use went to the server
        m.call("PlayerControllerMP#sendUseItem", m.get("Minecraft#playerController", mc), p, world, held);
        return true;
    }

    /** Minecraft.rightClickMouse on an entity: interact at a point on it, else plain interact. */
    boolean interact(Entity entity) {
        checkThread.run();
        Object mc = minecraft.get(), p = player(), e = find(entity);
        if (p == null || e == null) return false;
        Object controller = m.get("Minecraft#playerController", mc);
        double ex = (Double) m.get("Entity#posX", e), ey = (Double) m.get("Entity#posY", e), ez = (Double) m.get("Entity#posZ", e);
        double[] point = hitPoint((Double) m.get("Entity#posX", p), (Double) m.get("Entity#posY", p) + 1.62, (Double) m.get("Entity#posZ", p),
                (Float) m.get("Entity#rotationYaw", p), (Float) m.get("Entity#rotationPitch", p),
                ex, ey, ez, 0.6f, (Float) m.get("Entity#height", e));   // 0.6: a player's width, which NPCs are
        Object at = m.construct("Vec3", new Class<?>[] {double.class, double.class, double.class}, point[0], point[1], point[2]);
        Object hit = m.construct("MovingObjectPosition", new Class<?>[] {m.cls("Entity"), m.cls("Vec3")}, e, at);
        if (!(Boolean) m.call("PlayerControllerMP#isPlayerRightClickingOnEntity", controller, p, e, hit))
            m.call("PlayerControllerMP#interactWithEntitySendPacket", controller, p, e);
        return true;
    }

    /**
     * Where the look from the eyes meets the entity's box (grown by 0.1, as the game picks entities), as
     * the game's own right-click reports it; the middle of the box when the look misses it.
     */
    static double[] hitPoint(double eyeX, double eyeY, double eyeZ, float yaw, float pitch,
                             double x, double y, double z, float width, float height) {
        double half = width / 2.0 + 0.1;
        double[] lo = {x - half, y - 0.1, z - half}, hi = {x + half, y + height + 0.1, z + half};
        double yr = Math.toRadians(yaw), pr = Math.toRadians(pitch);
        double[] dir = {-Math.sin(yr) * Math.cos(pr), -Math.sin(pr), Math.cos(yr) * Math.cos(pr)};
        double[] eye = {eyeX, eyeY, eyeZ};
        double near = 0, far = Double.MAX_VALUE;
        for (int i = 0; i < 3; i++) {
            if (Math.abs(dir[i]) < 1e-9) {
                if (eye[i] < lo[i] || eye[i] > hi[i]) return new double[] {x, y + height / 2.0, z};
                continue;
            }
            double a = (lo[i] - eye[i]) / dir[i], b = (hi[i] - eye[i]) / dir[i];
            near = Math.max(near, Math.min(a, b));
            far = Math.min(far, Math.max(a, b));
        }
        if (near > far) return new double[] {x, y + height / 2.0, z};
        return new double[] {eye[0] + dir[0] * near, eye[1] + dir[1] * near, eye[2] + dir[2] * near};
    }

    /** Minecraft.clickMouse on an entity: swing, then attack. */
    boolean attack(Entity entity) {
        checkThread.run();
        Object mc = minecraft.get(), p = player(), e = find(entity);
        if (p == null || e == null) return false;
        m.call("EntityLivingBase#swingItem", p);
        m.call("PlayerControllerMP#attackEntity", m.get("Minecraft#playerController", mc), p, e);
        return true;
    }

    /** The game's entity behind a snapshot, if it's still in this world. */
    private Object find(Entity entity) {
        if (entity == null) return null;
        Object world = m.get("Minecraft#theWorld", minecraft.get());
        Object e = m.call("World#getEntityByID", world, entity.entityId());
        if (e == null) return null;
        if (entity.uuid() != null && !entity.uuid().equals(m.call("Entity#getUniqueID", e))) return null;   // someone else now
        return e;
    }

    private Object player() {
        Object mc = minecraft.get();
        return mc == null ? null : m.get("Minecraft#thePlayer", mc);
    }

    // ------------------------------------------------------------------ menus off the screen

    private static final class Take {
        final Object owner;
        final long until;
        final Consumer<ServerMenu> opened;

        Take(Object owner, long until, Consumer<ServerMenu> opened) {
            this.owner = owner;
            this.until = until;
            this.opened = opened;
        }
    }

    private final AtomicReference<Take> pending = new AtomicReference<>();
    private final AtomicReference<Menu> open = new AtomicReference<>();

    void takeNextMenu(Object owner, int ms, Consumer<ServerMenu> opened) {
        checkThread.run();
        if (opened == null) throw new IllegalArgumentException("opened");
        if (ms <= 0) {
            // 0 drops this owner's own ask, and leaves another plugin's alone
            pending.updateAndGet(t -> t != null && t.owner == owner ? null : t);
            return;
        }
        pending.set(new Take(owner, System.currentTimeMillis() + ms, opened));
    }

    /** Every packet from the server (network thread). */
    public void received(PacketReceiveEvent e) {
        switch (e.name()) {
            case "S2DPacketOpenWindow": opened(e); break;
            case "S30PacketWindowItems": {
                Menu menu = open.get();
                if (menu != null && menu.id == (Integer) m.call("S30PacketWindowItems#func_148911_c", e.packet())) {
                    e.cancel();   // not the game's window
                    menu.fill((Object[]) m.call("S30PacketWindowItems#getItemStacks", e.packet()));
                }
                break;
            }
            case "S2FPacketSetSlot": {
                Menu menu = open.get();
                if (menu != null && menu.id == (Integer) m.call("S2FPacketSetSlot#func_149175_c", e.packet())) {
                    e.cancel();
                    menu.set((Integer) m.call("S2FPacketSetSlot#func_149173_d", e.packet()), m.call("S2FPacketSetSlot#func_149174_e", e.packet()));
                }
                break;
            }
            case "S32PacketConfirmTransaction": {
                Menu menu = open.get();
                if (menu == null || menu.id != (Integer) m.call("S32PacketConfirmTransaction#getWindowId", e.packet())) break;
                e.cancel();
                if (!(Boolean) m.call("S32PacketConfirmTransaction#func_148888_e", e.packet())) {
                    // a refused click: the server takes no more until it's confirmed, as the game would
                    short action = (Short) m.call("S32PacketConfirmTransaction#getActionNumber", e.packet());
                    menu.sendSafely(m.construct("C0FPacketConfirmTransaction", new Class<?>[] {int.class, short.class, boolean.class},
                            menu.id, action, true));
                }
                break;
            }
            case "S2EPacketCloseWindow": {
                Menu menu = open.get();
                if (menu != null && menu.id == (Integer) m.get("S2EPacketCloseWindow#windowId", e.packet())) {
                    e.cancel();
                    menu.closedByServer();
                }
                break;
            }
            case "S07PacketRespawn":
            case "S01PacketJoinGame":
                worldChanged();
                break;
            default:
        }
    }

    private void opened(PacketReceiveEvent e) {
        Object packet = e.packet();
        Menu before = open.get();
        if (before != null) before.closedByServer();   // a new menu replaces it on the server
        Take take = pending.get();
        if (take == null || System.currentTimeMillis() > take.until) {
            if (take != null) pending.compareAndSet(take, null);
            return;
        }
        if (!pending.compareAndSet(take, null)) return;
        String title;
        try {
            title = (String) m.call("IChatComponent#getFormattedText", m.call("S2DPacketOpenWindow#getWindowTitle", packet));
        } catch (RuntimeException ex) {
            title = "";
        }
        Menu menu = new Menu(take.owner, (Integer) m.call("S2DPacketOpenWindow#getWindowId", packet), title == null ? "" : title,
                (Integer) m.call("S2DPacketOpenWindow#getSlotCount", packet));
        open.set(menu);
        e.cancel();   // the game never opens it
        onClient.accept(() -> {
            try {
                take.opened.accept(menu);
            } catch (Throwable t) {
                log.error("a plugin's menu handler failed", t);
            }
        });
    }

    /** A new world or a disconnect: menus are gone. */
    public void worldChanged() {
        Menu menu = open.getAndSet(null);
        if (menu != null) menu.closed = true;
    }

    private final class Menu implements ServerMenu {
        final Object owner;
        final int id, size;
        final String title;
        final Object[] stacks;
        final Item[] shown;
        volatile long changedAt;
        volatile boolean closed;
        private final AtomicInteger action = new AtomicInteger();

        Menu(Object owner, int id, String title, int size) {
            this.owner = owner;
            this.id = id;
            this.title = title;
            this.size = Math.max(0, size);
            this.stacks = new Object[this.size];
            this.shown = new Item[this.size];
        }

        synchronized void fill(Object[] all) {
            for (int i = 0; i < size; i++) put(i, all != null && i < all.length ? all[i] : null);
            changedAt = System.currentTimeMillis();
        }

        synchronized void set(int slot, Object stack) {
            if (slot < 0 || slot >= size) return;   // your inventory below the menu
            put(slot, stack);
            changedAt = System.currentTimeMillis();
        }

        private void put(int slot, Object stack) {
            stacks[slot] = stack;
            Item item = null;
            try {
                item = stack == null ? null : items.apply(stack);
            } catch (RuntimeException ex) {
                log.error("can't read a menu item", ex);
            }
            shown[slot] = item;
        }

        void closedByServer() {
            closed = true;
            open.compareAndSet(this, null);
        }

        void sendSafely(Object packet) {
            try {
                send.accept(packet);
            } catch (RuntimeException ex) {   // not connected any more
                closedByServer();
            }
        }

        @Override public int windowId() { return id; }
        @Override public String title() { return title; }
        @Override public int size() { return size; }

        @Override
        public synchronized Item item(int slot) { return slot < 0 || slot >= size ? null : shown[slot]; }

        @Override public long changedAt() { return changedAt; }

        @Override
        public boolean click(int slot) {
            if (closed) return false;
            if (slot < 0 || slot >= size) throw new IllegalArgumentException("slot " + slot + " (0 to " + (size - 1) + ")");
            Object stack;
            synchronized (this) {
                stack = stacks[slot];
            }
            short n = (short) action.incrementAndGet();
            sendSafely(m.construct("C0EPacketClickWindow",
                    new Class<?>[] {int.class, int.class, int.class, int.class, m.cls("ItemStack"), short.class},
                    id, slot, 0, 0, stack, n));
            return !closed;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            open.compareAndSet(this, null);
            sendSafely(m.construct("C0DPacketCloseWindow", new Class<?>[] {int.class}, id));
        }

        @Override public boolean closed() { return closed; }

        @Override public String toString() { return "menu " + id + " \"" + title + "\" (" + size + " slots)"; }
    }

    // ------------------------------------------------------------------ a plugin's view

    private final class Owned implements Controls {
        final Object owner;

        Owned(Object owner) { this.owner = owner; }

        @Override public CompletableFuture<Boolean> turn(float yaw, float pitch, int ms) { return ControlsImpl.this.turn(owner, yaw, pitch, ms); }

        @Override
        public void stopTurn() {
            checkThread.run();
            Turn t = turn;
            if (t != null && t.owner == owner) end(false);   // another plugin's turn isn't this one's to stop
        }

        @Override public boolean selectSlot(int slot) { return ControlsImpl.this.selectSlot(slot); }
        @Override public boolean useItem() { return ControlsImpl.this.useItem(); }
        @Override public boolean interact(Entity entity) { return ControlsImpl.this.interact(entity); }
        @Override public boolean attack(Entity entity) { return ControlsImpl.this.attack(entity); }

        @Override
        public void takeNextMenu(int ms, Consumer<ServerMenu> opened) { ControlsImpl.this.takeNextMenu(owner, ms, opened); }
    }
}
