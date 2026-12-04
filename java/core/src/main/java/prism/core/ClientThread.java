package prism.core;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

import prism.api.Logger;

/**
 * Runs code on Minecraft's client thread through Minecraft#addScheduledTask, found by its
 * shape (instance method taking one Runnable) so it works with every naming scheme.
 */
final class ClientThread {
    private static final Logger log = CoreLog.forSource("core");
    private static Class<?> mcClass;
    private static Method getInstance, addTask;
    private static boolean warned;
    /** The thread that runs game ticks (seen by the tick hook). */
    private static volatile Thread clientThread;

    static void init(Class<?> minecraft) {
        mcClass = minecraft;
        for (Method m : minecraft.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers()) && m.getParameterCount() == 0
                    && m.getReturnType() == minecraft) {
                getInstance = m;
            }
            if (!Modifier.isStatic(m.getModifiers()) && m.getParameterCount() == 1
                    && m.getParameterTypes()[0] == Runnable.class) {
                // addScheduledTask returns a ListenableFuture; prefer that one if there are several
                if (addTask == null || m.getReturnType().getName().endsWith("ListenableFuture")) addTask = m;
            }
        }
        if (getInstance != null) getInstance.setAccessible(true);
        if (addTask != null) addTask.setAccessible(true);
        log.info("client thread: " + (getInstance != null && addTask != null ? "ready" : "not found"));
    }

    static Object minecraft() {
        if (getInstance == null) return null;
        try {
            return getInstance.invoke(null);
        } catch (Exception e) {
            return null;
        }
    }

    static Class<?> minecraftClass() { return mcClass; }

    private static final java.util.Queue<Runnable> nextTick = new java.util.concurrent.ConcurrentLinkedQueue<>();

    /** Called from the tick hook: remembers which thread is the client thread and runs {@link #nextTick} tasks. */
    private static volatile long ticks;

    /** How many game ticks have started since Prism loaded. */
    static long ticks() { return ticks; }

    static void markTick() {
        if (clientThread == null) clientThread = Thread.currentThread();
        ticks++;
        Runnable r;
        while ((r = nextTick.poll()) != null) {
            try {
                r.run();
            } catch (Throwable t) {
                log.error("task failed", t);
            }
        }
    }

    /**
     * Runs a task at the start of the next game tick, on the client thread. Unlike {@link #run}, never runs
     * it right away, even on the client thread: e.g. a screen opened from a chat command must open after the
     * chat has closed. Falls back to {@link #run} until the tick hook has been seen.
     */
    static void nextTick(Runnable task) {
        if (clientThread == null) run(task);
        else nextTick.add(task);
    }

    static boolean isClientThread() { return Thread.currentThread() == clientThread; }

    /** False until the first tick (or if the tick hook couldn't be placed). */
    static boolean clientThreadKnown() { return clientThread != null; }

    static void run(Runnable task) {
        Object mc = minecraft();
        if (mc != null && addTask != null) {
            try {
                addTask.invoke(mc, task);
                return;
            } catch (Exception e) {
                log.error("addScheduledTask failed", e);
            }
        }
        if (!warned) {
            warned = true;
            log.warn("client thread not available, running tasks directly");
        }
        task.run();
    }
}
