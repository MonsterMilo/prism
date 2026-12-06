package prism.core;

import prism.api.Logger;
import prism.core.hook.Hooks;

/**
 * Puts the tick hook back when something else takes it out. Another agent or a client's own
 * transformer retransforming the game's main class starts again from the class file, which drops
 * Prism's patch without any error: then ticks stop reaching Prism (no menu key, no /prism menu, no
 * TickEvent) while the game goes on. Frames being drawn while no tick has come for a while means
 * exactly that, since the game ticks 20 times a second whatever it draws.
 */
final class HookWatch {
    /** No tick for this long while frames are drawn: the tick hook is gone. */
    private static final long STALE = Long.getLong("prism.hooks.staleMs", 3000L) * 1_000_000L;
    /** At most one repair this often, and a few in all (something taking it out again every time). */
    private static final long REPAIR_GAP = 30_000_000_000L;
    private static final int MAX_REPAIRS = 10;

    private final Hooks hooks;
    private final Logger log;
    private volatile long lastTick = System.nanoTime();
    private volatile boolean repairing;
    private long lastRepair;
    private int repairs;

    HookWatch(Hooks hooks, Logger log) {
        this.hooks = hooks;
        this.log = log;
    }

    /** Client thread, every tick. */
    void ticked() { lastTick = System.nanoTime(); }

    /** Client thread, every frame with a HUD. */
    void frame() {
        long now = System.nanoTime();
        if (now - lastTick < STALE || repairing || !hooks.placed("tick")) return;
        if (repairs >= MAX_REPAIRS || (repairs > 0 && now - lastRepair < REPAIR_GAP)) return;
        repairing = true;
        lastRepair = now;
        repairs++;
        // not on the client thread: retransforming takes a moment, and the game keeps drawing meanwhile
        Thread t = new Thread(() -> {
            try {
                log.warn("the tick hook stopped (something else reloaded the game's main class): putting Prism's hooks back");
                int n = hooks.repair("tick");
                log.info("put " + n + " hook(s) back" + (repairs >= MAX_REPAIRS ? "; won't try again this session" : ""));
            } catch (Throwable x) {
                log.error("couldn't put the hooks back", x);
            } finally {
                lastTick = System.nanoTime();
                repairing = false;
            }
        }, "Prism hook repair");
        t.setDaemon(true);
        t.start();
    }
}
