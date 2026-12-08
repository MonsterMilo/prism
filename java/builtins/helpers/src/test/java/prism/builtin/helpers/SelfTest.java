package prism.builtin.helpers;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import prism.api.game.Entity;
import prism.api.game.GameMode;
import prism.api.game.TabEntry;
import prism.api.game.Team;

/** Generator timers and teammate status lines (run by {@code gradle check}). */
public final class SelfTest {
    private SelfTest() {}

    private static int failed;

    private static void check(boolean ok, String what) {
        if (!ok) {
            failed++;
            System.err.println("FAIL " + what);
        }
    }

    /** A test double for an API interface: each method returns the value under its name. */
    @SuppressWarnings("unchecked")
    private static <T> T fake(Class<T> type, Map<String, Object> values) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (p, m, a) -> {
            if (values.containsKey(m.getName())) return values.get(m.getName());
            if (m.isDefault()) return null;
            Class<?> r = m.getReturnType();
            if (r == boolean.class) return false;
            if (r == int.class) return 0;
            if (r == float.class) return 0f;
            if (r == double.class) return 0d;
            return null;
        });
    }

    private static Entity stand(double x, String name) {
        Map<String, Object> v = new HashMap<>();
        v.put("type", "ArmorStand");
        v.put("x", x);
        v.put("customName", name);
        return fake(Entity.class, v);
    }

    private static TabEntry entry(String name, String team) {
        Map<String, Object> v = new HashMap<>();
        v.put("name", name);
        v.put("gameMode", GameMode.SURVIVAL);
        v.put("team", fake(Team.class, Collections.singletonMap("name", team)));
        return fake(TabEntry.class, v);
    }

    private static void gens() {
        Gens g = new Gens();
        g.start(0, false);
        for (String line : new String[] {"Emerald Generators have been upgraded to Tier II", "Emerald Generators have been upgraded to Tier III"})
            g.chat(line, 0);
        List<Entity> holo = new ArrayList<>();
        holo.add(stand(5, "Tier III"));
        holo.add(stand(5, "Emerald"));
        holo.add(stand(5, "Spawns in 40 seconds"));
        g.holograms(holo, 0);
        check(g.left(Gens.EMERALD, 0) == 40, "hologram sets the emerald time");
        // next game, 4v4v4v4: Emerald III from the table again, not the 40 s seen last game
        g.stop();
        g.start(0, true);
        g.chat("Emerald Generators have been upgraded to Tier II", 0);
        g.chat("Emerald Generators have been upgraded to Tier III", 0);
        check(g.left(Gens.EMERALD, 0) == 27, "learned Emerald III time is per game, got " + g.left(Gens.EMERALD, 0));
    }

    private static void team() {
        prism.builtin.helpers.Team t = new prism.builtin.helpers.Team();
        t.start();
        List<TabEntry> tab = new ArrayList<>();
        tab.add(entry("Me", "Red"));
        tab.add(entry("Bob", "Red"));
        tab.add(entry("Ann", "Red"));
        t.tab(tab, "Me", 0);
        t.chat("Bob disconnected.", 0);
        t.chat("Ann was killed by Zed. FINAL KILL!", 0);
        tab.remove(2);
        tab.remove(1);
        t.tab(tab, "Me", 1000);
        String line = t.line(1000);
        check(line != null && line.contains("Bob §8DC"), "DC mate stays after leaving tab: " + line);
        check(line != null && line.contains("Ann §cout"), "out mate stays after leaving tab: " + line);
        t.chat("Bob reconnected.", 2000);
        tab.add(entry("Bob", "Red"));
        t.tab(tab, "Me", 2000);
        line = t.line(2000);
        check(line != null && !line.contains("Bob"), "reconnected mate is fine: " + line);
    }

    public static void main(String[] args) {
        gens();
        team();
        if (failed > 0) {
            System.err.println(failed + " helpers self test(s) failed");
            System.exit(1);
        }
        System.out.println("helpers self tests passed");
    }
}
