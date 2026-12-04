package prism.core.hook;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import prism.api.Logger;
import prism.core.Native;

/**
 * Places hooks into game classes when Prism starts and takes them out again when it stops.
 * Hooks need JVMTI retransformation (the agent turns it on). Each class is patched in one go,
 * starting from the bytes the game is running, so other patches (Lunar's own) are kept.
 */
public final class Hooks {
    /**
     * Left behind after unloading: a thread can still be inside an old, patched method version
     * (JVMTI only swaps code for new calls), so the key must never be null. Made by a JDK class
     * so it doesn't keep Prism's class loader alive: tests args == null, which is never true.
     */
    private static final Predicate<Object[]> NOOP = Predicate.isEqual(null);

    private final ClassLoader gameLoader;
    private final String mappings;
    private final Logger log;
    private final List<Hook> hooks = new ArrayList<>();
    private final List<Class<?>> patched = new ArrayList<>();
    private final java.nio.file.Path bootDir;
    /** prism.boot.HookTable.HOOKS, or null: then handlers live in system properties. */
    private Map<String, Object> table;
    /** Hooks whose handler went into system properties (their class's loader can't see the table). */
    private final List<Hook> inProperties = new ArrayList<>();

    /** @param bootDir where the hook table's jar is written (see {@link BootTable}) */
    public Hooks(ClassLoader gameLoader, String mappings, Logger log, java.nio.file.Path bootDir) {
        this.gameLoader = gameLoader;
        this.mappings = mappings;
        this.log = log;
        this.bootDir = bootDir;
    }

    public void add(Hook h) { hooks.add(h); }

    private final java.util.Set<String> placedIds = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Whether the hook with this id was placed by {@link #install}. */
    public boolean placed(String id) { return placedIds.contains(id); }

    /** Patches every class that has hooks. Returns how many hooks were placed. */
    public int install() {
        table = BootTable.open(bootDir, log);
        Map<String, List<Hook>> byClass = new LinkedHashMap<>();
        for (Hook h : hooks) byClass.computeIfAbsent(h.owner(mappings), k -> new ArrayList<>()).add(h);
        int placed = 0;
        for (Map.Entry<String, List<Hook>> e : byClass.entrySet()) {
            List<Hook> list = e.getValue();
            Class<?> cls;
            try {
                cls = Class.forName(e.getKey().replace('/', '.'), false, gameLoader);
            } catch (Throwable t) {
                for (Hook h : list) {
                    if (h.optional) log.info("hook " + h.id + ": skipped (" + e.getKey() + " not on this client)");
                    else log.warn("hook " + h.id + ": class " + e.getKey() + " not found");
                }
                continue;
            }
            boolean useTable = table != null && BootTable.visibleFrom(cls.getClassLoader());
            for (Hook h : list) {   // before any patched code can run
                if (useTable) {
                    table.put(h.key(), guarded(h));
                } else {
                    System.getProperties().put(h.key(), guarded(h));
                    inProperties.add(h);
                }
            }
            if (table != null && !useTable) log.info("hooks in " + e.getKey() + ": using system properties");
            Patcher.Result[] result = new Patcher.Result[1];
            Throwable[] failure = new Throwable[1];
            int code = Native.retransform(cls, bytes -> {
                try {
                    result[0] = Patcher.patch(bytes, list, mappings, useTable);
                    return result[0].bytes;
                } catch (Throwable t) {
                    failure[0] = t;
                    return null;
                }
            });
            if (failure[0] != null) log.error("hooks: patching " + e.getKey() + " failed", failure[0]);
            if (code != 0 || result[0] == null) {
                for (Hook h : list) log.warn("hook " + h.id + ": not placed (JVMTI " + code + ")");
                continue;
            }
            if (result[0].bytes != null) patched.add(cls);
            for (int i = 0; i < list.size(); i++) {
                String problem = result[0].problems[i];
                if (problem == null) {
                    placed++;
                    placedIds.add(list.get(i).id);
                    log.info("hook " + list.get(i).id + ": ok");
                } else {
                    log.warn("hook " + list.get(i).id + ": " + problem);
                }
            }
        }
        return placed;
    }

    /** Nothing Prism (or a plugin) throws in a hook may reach the game's code. */
    private Predicate<Object[]> guarded(Hook h) {
        long[] fails = new long[1];
        return args -> {
            try {
                return h.handler.test(args);
            } catch (Throwable t) {
                long n = ++fails[0];
                if (n == 1) log.error("hook " + h.id + " failed", t);
                else if (n % 1000 == 0) log.warn("hook " + h.id + " failed " + n + " times");
                return false;
            }
        };
    }

    /** Puts every patched class back the way the game had it. */
    public void uninstall() {
        boolean allRestored = true;
        for (Class<?> cls : patched) {
            int code = Native.retransform(cls, null);
            if (code != 0) {
                allRestored = false;
                log.warn("hooks: couldn't restore " + cls.getName() + " (JVMTI " + code + ")");
            }
        }
        patched.clear();
        // old method versions can still be running: their key must keep a handler
        if (table != null) for (Hook h : hooks) table.replace(h.key(), NOOP);
        for (Hook h : inProperties) System.getProperties().put(h.key(), NOOP);
        inProperties.clear();
        log.info(allRestored ? "hooks removed" : "hooks removed (some classes still call a no-op)");
    }
}
