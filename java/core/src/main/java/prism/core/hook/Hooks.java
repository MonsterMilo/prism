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
    private ClientReport report = new ClientReport();

    /** Writes logs/client.log (see {@link ClientReport}), only when the player asks; returns the reply. */
    public String writeReport(java.nio.file.Path logs, String prismVersion) {
        ClientReport r = report;
        if (r == null) return "No client report: Prism isn't hooked in";
        try {
            r.write(logs, prismVersion, mappings, gameLoader);
            log.info("client report written");
            return "Client report saved. Report a bug sends it";
        } catch (Throwable t) {
            log.warn("client report: " + t);
            return "Couldn't save the client report";
        }
    }

    private void outcome(String cls, Hook h, String result) {
        if (report != null) report.hook(cls, h, result);
    }

    /** Whether the hook with this id was placed by {@link #install}. */
    public boolean placed(String id) { return placedIds.contains(id); }

    /** The hooks by the class they go in (internal name), from {@link #install}. */
    private final Map<String, List<Hook>> byClass = new LinkedHashMap<>();

    /** Patches every class that has hooks. Returns how many hooks were placed. */
    public synchronized int install() {
        table = BootTable.open(bootDir, log);
        byClass.clear();
        for (Hook h : hooks) byClass.computeIfAbsent(h.owner(mappings), k -> new ArrayList<>()).add(h);
        int placed = 0;
        for (Map.Entry<String, List<Hook>> e : byClass.entrySet()) placed += installClass(e.getKey(), e.getValue(), false);
        return placed;
    }

    /**
     * Patches the class hook {@code id} is in again, with all its hooks: something else (another
     * agent, a client's own transformer) retransformed it, which starts from the class file and drops
     * Prism's patch without a word. Returns how many hooks went back in.
     */
    public synchronized int repair(String id) {
        if (report == null) return 0;   // uninstalled
        for (Map.Entry<String, List<Hook>> e : byClass.entrySet()) {
            for (Hook h : e.getValue()) if (h.id.equals(id)) return installClass(e.getKey(), e.getValue(), true);
        }
        return 0;
    }

    private int installClass(String owner, List<Hook> all, boolean again) {
        List<Hook> list = all;
        int placed = 0;
        Class<?> cls;
        try {
            cls = Class.forName(owner.replace('/', '.'), false, gameLoader);
        } catch (Throwable t) {
            for (Hook h : list) {
                if (h.optional) log.info("hook " + h.id + ": skipped (" + owner + " not on this client)");
                else log.warn("hook " + h.id + ": class " + owner + " not found");
                outcome(owner, h, "class not on this client");
            }
            return 0;
        }
        boolean useTable = table != null && BootTable.visibleFrom(cls.getClassLoader());
        for (Hook h : list) {   // before any patched code can run
            if (useTable) {
                table.put(h.key(), guarded(h));
            } else {
                System.getProperties().put(h.key(), guarded(h));
                if (!inProperties.contains(h)) inProperties.add(h);
            }
        }
        if (table != null && !useTable && !again) log.info("hooks in " + owner + ": using system properties");
        Try t = place(cls, list, useTable, null);
        if (t.code != 0 && t.code != -1) {
            // the game's class failed verification with our frames (Badlion): let ASM work them out again
            log.info("hooks in " + owner + ": JVMTI " + t.code + ", trying again with frames worked out again");
            t = place(cls, list, useTable, gameLoader);
        }
        Map<Hook, String> problems = new java.util.HashMap<>();
        if (t.code != 0 && t.code != -1 && list.size() > 1) {
            // one hook may break the class: try each alone, then place the ones that work together
            List<Hook> good = new ArrayList<>();
            for (Hook h : list) {
                Try one = place(cls, java.util.Collections.singletonList(h), useTable, gameLoader);
                if (one.code == 0 && one.result != null && one.result.problems[0] == null) good.add(h);
                else problems.put(h, one.code != 0 ? "not placed (breaks the class: JVMTI " + one.code + ")"
                        : one.result == null ? "not placed (patching failed)" : one.result.problems[0]);
            }
            list = good;
            t = good.isEmpty() ? t : place(cls, good, useTable, gameLoader);
            if (good.isEmpty()) {
                Native.retransform(cls, null);   // the last single try may have left a hook in
            }
        }
        for (Map.Entry<Hook, String> p : problems.entrySet()) {
            if (covered(p.getKey(), list)) notNeeded(owner, p.getKey());
            else {
                log.warn("hook " + p.getKey().id + ": " + p.getValue());
                outcome(owner, p.getKey(), p.getValue());
            }
        }
        if (list.isEmpty()) return 0;
        if (t.code != 0 || t.result == null) {
            for (Hook h : list) {
                log.warn("hook " + h.id + ": not placed (JVMTI " + t.code + ")");
                outcome(owner, h, "not placed (JVMTI " + t.code + ")");
            }
            return 0;
        }
        if (t.result.bytes != null && !patched.contains(cls)) patched.add(cls);
        List<Hook> in = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) if (t.result.problems[i] == null) in.add(list.get(i));
        for (int i = 0; i < list.size(); i++) {
            String problem = t.result.problems[i];
            if (problem != null && covered(list.get(i), in)) {
                notNeeded(owner, list.get(i));
            } else if (problem == null) {
                placed++;
                placedIds.add(list.get(i).id);
                log.info("hook " + list.get(i).id + (again ? ": put back" : ": ok"));
                outcome(owner, list.get(i), "ok");
            } else {
                log.warn("hook " + list.get(i).id + ": " + problem);
                outcome(owner, list.get(i), problem);
            }
        }
        return placed;
    }

    /** Whether a hook that stands in for {@code h} (same group) is among {@code placed}. */
    private static boolean covered(Hook h, List<Hook> placed) {
        if (h.group == null) return false;
        for (Hook o : placed) if (o != h && h.group.equals(o.group)) return true;
        return false;
    }

    private void notNeeded(String cls, Hook h) {
        log.info("hook " + h.id + ": not needed (" + h.group + " went in)");
        outcome(cls, h, "not needed (" + h.group + " went in)");
    }

    /** One retransform of a class with these hooks: the JVMTI code and what the patcher did. */
    private static final class Try {
        int code;
        Patcher.Result result;
    }

    /** @param frames null to keep the class's frames, else the loader ASM asks while working them out */
    private Try place(Class<?> cls, List<Hook> list, boolean useTable, ClassLoader frames) {
        Try t = new Try();
        Throwable[] failure = new Throwable[1];
        ClientReport r = report;
        t.code = Native.retransform(cls, bytes -> {
            try {
                if (r != null) r.saw(cls.getName().replace('.', '/'), bytes);
                t.result = Patcher.patch(bytes, list, mappings, useTable, frames);
                return t.result.bytes;
            } catch (Throwable x) {
                failure[0] = x;
                return null;
            }
        });
        if (failure[0] != null) {
            log.error("hooks: patching " + cls.getName() + " failed", failure[0]);
            t.result = null;
        }
        return t;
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
    public synchronized void uninstall() {
        boolean allRestored = true;
        for (Class<?> cls : patched) {
            int code = Native.retransform(cls, null);
            if (code != 0) {
                allRestored = false;
                log.warn("hooks: couldn't restore " + cls.getName() + " (JVMTI " + code + ")");
            }
        }
        patched.clear();
        report = null;
        // old method versions can still be running: their key must keep a handler
        if (table != null) for (Hook h : hooks) table.replace(h.key(), NOOP);
        for (Hook h : inProperties) System.getProperties().put(h.key(), NOOP);
        inProperties.clear();
        log.info(allRestored ? "hooks removed" : "hooks removed (some classes still call a no-op)");
    }
}
