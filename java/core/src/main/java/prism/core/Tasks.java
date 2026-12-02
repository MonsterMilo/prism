package prism.core;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import prism.api.Logger;
import prism.api.Scheduler;

/** One timer thread for everyone; the work itself always runs on the client thread. */
final class Tasks {
    private static volatile ScheduledThreadPoolExecutor timer;

    static synchronized void start() {
        ScheduledThreadPoolExecutor t = new ScheduledThreadPoolExecutor(1, r -> {
            Thread th = new Thread(r, "Prism Timer");
            th.setDaemon(true);
            return th;
        });
        // a cancelled task leaves the queue right away, so it can't keep an unloaded plugin's classes alive
        t.setRemoveOnCancelPolicy(true);
        timer = t;
    }

    static synchronized void stop() {
        if (timer != null) timer.shutdownNow();
        timer = null;
    }

    private static ScheduledThreadPoolExecutor timer() {
        ScheduledThreadPoolExecutor t = timer;
        if (t == null) throw new IllegalStateException("Prism is stopping");
        return t;
    }

    /** Runs {@code task} on the timer thread after a delay (Prism's own short jobs, not plugins'). */
    static void schedule(Runnable task, long delay, TimeUnit unit) {
        ScheduledThreadPoolExecutor t = timer;
        if (t != null) t.schedule(task, delay, unit);
    }

    /** A plugin's scheduler: everything it scheduled is cancelled by {@link #close()}. */
    static final class Owned implements Scheduler {
        private final Logger log;
        /** Scheduled and not finished yet (finished ones are removed, so this stays small). */
        private final Set<ScheduledFuture<?>> futures = ConcurrentHashMap.newKeySet();
        private volatile boolean closed;

        Owned(Logger log) { this.log = log; }

        private Runnable guarded(Runnable task) {
            return () -> {
                if (closed) return;
                try {
                    task.run();
                } catch (Throwable t) {
                    log.error("task failed", t);
                }
            };
        }

        @Override
        public void runOnClientThread(Runnable task) {
            if (!closed) ClientThread.run(guarded(task));
        }

        @Override
        public Task later(long delayMs, Runnable task) {
            if (closed) return () -> {};
            Runnable run = guarded(task);
            ScheduledFuture<?>[] self = new ScheduledFuture<?>[1];
            ScheduledFuture<?> f = timer().schedule(() -> {
                ClientThread.run(run);
                synchronized (self) {
                    if (self[0] != null) futures.remove(self[0]);
                }
            }, delayMs, TimeUnit.MILLISECONDS);
            synchronized (self) {
                self[0] = f;
                if (!f.isDone()) futures.add(f);
            }
            return track(f);
        }

        @Override
        public Task every(long periodMs, Runnable task) {
            if (closed) return () -> {};
            Runnable run = guarded(task);
            // while the client thread is busy (e.g. loading a world) runs don't pile up: at most one waits
            AtomicBoolean queued = new AtomicBoolean();
            ScheduledFuture<?> f = timer().scheduleAtFixedRate(() -> {
                if (!queued.compareAndSet(false, true)) return;
                ClientThread.run(() -> {
                    queued.set(false);
                    run.run();
                });
            }, periodMs, periodMs, TimeUnit.MILLISECONDS);
            futures.add(f);
            return track(f);
        }

        private Task track(ScheduledFuture<?> f) {
            if (futures.size() > 256) futures.removeIf(Future::isDone);
            return () -> {
                f.cancel(false);
                futures.remove(f);
            };
        }

        void close() {
            closed = true;
            for (ScheduledFuture<?> f : futures) f.cancel(false);
            futures.clear();
        }
    }
}
