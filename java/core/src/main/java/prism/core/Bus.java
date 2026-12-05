package prism.core;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import prism.api.EventBus;
import prism.api.Logger;
import prism.api.Subscription;

/** The one event bus. Plugins get an {@link Owned} view so their handlers can be removed together. */
final class Bus {
    private static final class Handler {
        final Class<?> type;
        final Consumer<Object> fn;
        final Owned owner;

        @SuppressWarnings("unchecked")
        Handler(Class<?> type, Consumer<?> fn, Owned owner) {
            this.type = type;
            this.fn = (Consumer<Object>) fn;
            this.owner = owner;
        }
    }

    private final List<Handler> handlers = new CopyOnWriteArrayList<>();
    private final Logger log = CoreLog.forSource("events");
    /** "owner|event|where it threw" -> {times, last logged ms}: a handler failing every frame logs once a minute. */
    private final Map<String, long[]> failures = new ConcurrentHashMap<>();

    <E> E post(E event) {
        for (Handler h : handlers) {
            if (!h.type.isInstance(event)) continue;
            try {
                h.fn.accept(event);
            } catch (Throwable t) {
                failed(h, event, t);
            }
        }
        return event;
    }

    /** Whether anyone listens for this event type (to skip building one every frame for nobody). */
    boolean hasListeners(Class<?> type) {
        for (Handler h : handlers) if (h.type.isAssignableFrom(type)) return true;
        return false;
    }

    private void failed(Handler h, Object event, Throwable t) {
        String who = (h.owner == null ? "core" : h.owner.name) + " failed handling " + event.getClass().getSimpleName();
        StackTraceElement[] st = t.getStackTrace();
        String key = who + "|" + t.getClass().getName() + "|" + (st.length > 0 ? st[0] : "");
        if (failures.size() > 1000) failures.clear();
        long[] f = failures.computeIfAbsent(key, k -> new long[2]);
        long now = System.currentTimeMillis();
        synchronized (f) {
            f[0]++;
            if (f[0] == 1) {
                f[1] = now;
                log.error(who, t);
            } else if (now - f[1] >= 60_000) {
                f[1] = now;
                log.warn(who + " again (" + f[0] + " times so far): " + t);
            }
        }
    }

    Owned owned(String name) { return new Owned(name); }

    /** One plugin's view of the bus. */
    final class Owned implements EventBus {
        final String name;
        private volatile boolean closed;

        Owned(String name) { this.name = name; }

        @Override
        public <E> Subscription on(Class<E> type, Consumer<? super E> handler) {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(handler, "handler");
            if (closed) throw new IllegalStateException("plugin is disabled");
            Handler h = new Handler(type, handler, this);
            handlers.add(h);
            return () -> handlers.remove(h);
        }

        @Override
        public <E> E post(E event) {
            Objects.requireNonNull(event, "event");
            // Prism's own events come from the game; a plugin faking one would fool everyone else
            if (event.getClass().getName().startsWith("prism.api.event."))
                throw new IllegalArgumentException(event.getClass().getSimpleName() + " is posted by Prism only");
            // who a nick is: only Prism's Nicks says so (Stats and Blacklist Tags trust it)
            if (event instanceof prism.api.nicks.NickNamedEvent && !"nicks".equals(name))
                throw new IllegalArgumentException("NickNamedEvent is posted by Prism's Nicks only");
            // who's risky: only Prism's Blacklist Tags says so (the sniper finder trusts it)
            if (event instanceof prism.api.tags.PlayerTaggedEvent && !"tags".equals(name))
                throw new IllegalArgumentException("PlayerTaggedEvent is posted by Prism's Blacklist Tags only");
            if (event instanceof prism.api.lobby.PregameEvent && !"lobby".equals(name))
                throw new IllegalArgumentException("PregameEvent is posted by Prism's Pregame only");
            return Bus.this.post(event);
        }

        void close() {
            closed = true;
            handlers.removeIf(h -> h.owner == this);
        }
    }
}
