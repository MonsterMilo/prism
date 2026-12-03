package prism.builtin.helpers;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Your team's traps (in queue order) and upgrades, from the server's lines: "Name purchased Reveal
 * Trap" (your team only, your own name too), "Miner Fatigue Trap was set off!", and the Reveal
 * Trap's own "Reveal trap set off by Name from Blue team!".
 */
final class Base {
    private static final Pattern PURCHASED = Pattern.compile("^[A-Za-z0-9_]{1,16} purchased (.+?)$");
    private static final Pattern SET_OFF = Pattern.compile("^(.+?) was set off!$");
    private static final Pattern SET_OFF_BY = Pattern.compile("^(.+?) trap set off by .+$", Pattern.CASE_INSENSITIVE);
    private static final Pattern LEVEL = Pattern.compile("^(.+?) (I{1,3}|IV)$");
    private static final int MAX_TRAPS = 3;

    private static final Map<String, String> TRAPS = new LinkedHashMap<>();
    /** Upgrade (without its level) -> how the strip shows it; forges are one upgrade with levels. */
    private static final Map<String, String> UPGRADES = new LinkedHashMap<>();
    private static final Map<String, Integer> FORGES = new LinkedHashMap<>();

    static {
        TRAPS.put("blindness trap", "Blindness");
        TRAPS.put("it's a trap!", "Blindness");
        TRAPS.put("counter-offensive trap", "Counter-Offensive");
        TRAPS.put("reveal trap", "Reveal");
        TRAPS.put("alarm trap", "Reveal");
        TRAPS.put("miner fatigue trap", "Fatigue");
        TRAPS.put("miner fatigue", "Fatigue");
        UPGRADES.put("Sharpened Swords", "Sharp");
        UPGRADES.put("Reinforced Armor", "Prot");
        UPGRADES.put("Maniac Miner", "Haste");
        UPGRADES.put("Forge", "Forge");
        UPGRADES.put("Heal Pool", "Heal Pool");
        UPGRADES.put("Dragon Buff", "Dragon");
        UPGRADES.put("Cushioned Boots", "Boots");
        FORGES.put("Iron Forge", 1);
        FORGES.put("Golden Forge", 2);
        FORGES.put("Emerald Forge", 3);
        FORGES.put("Molten Forge", 4);
    }

    private final List<String> traps = new ArrayList<>();
    /** Upgrade -> its level (1 for one without levels), in the order of {@link #UPGRADES}. */
    private final Map<String, Integer> upgrades = new LinkedHashMap<>();
    private boolean running;

    void start() {
        running = true;
        traps.clear();
        upgrades.clear();
    }

    void stop() {
        running = false;
        traps.clear();
        upgrades.clear();
    }

    /** True when the line was about your base. */
    boolean chat(String line) {
        if (!running) return false;
        Matcher m = PURCHASED.matcher(line);
        if (m.matches()) {
            String what = m.group(1).trim();
            String trap = TRAPS.get(what.toLowerCase(Locale.ROOT));
            if (trap != null) {
                if (traps.size() < MAX_TRAPS) traps.add(trap);
                return true;
            }
            return upgrade(what);
        }
        m = SET_OFF.matcher(line);
        String fired = m.matches() ? m.group(1) : null;
        if (fired == null) {
            Matcher by = SET_OFF_BY.matcher(line);
            if (by.matches()) fired = by.group(1) + " Trap";
        }
        if (fired != null) {
            String trap = TRAPS.get(fired.trim().toLowerCase(Locale.ROOT));
            if (trap == null) return false;
            if (!traps.remove(trap) && !traps.isEmpty()) traps.remove(0);
            return true;
        }
        return false;
    }

    private boolean upgrade(String what) {
        Integer forge = FORGES.get(what);
        if (forge != null) {
            upgrades.put("Forge", forge);
            return true;
        }
        int level = 1;
        String name = what;
        Matcher l = LEVEL.matcher(what);
        if (l.matches() && UPGRADES.containsKey(l.group(1))) {
            name = l.group(1);
            level = Gens.roman(l.group(2));
        }
        if (!UPGRADES.containsKey(name)) return false;
        upgrades.merge(name, level, Math::max);
        return true;
    }

    /** "Blindness › Reveal", or null with no trap (nothing is shown then). */
    String traps() {
        if (traps.isEmpty()) return null;
        return String.join(" §8› §f", traps);
    }

    /** "Sharp · Prot II · Forge III", or null with no upgrade. */
    String upgrades() {
        if (upgrades.isEmpty()) return null;
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, String> u : UPGRADES.entrySet()) {
            Integer level = upgrades.get(u.getKey());
            if (level == null) continue;
            if (out.length() > 0) out.append(" §8· §f");
            out.append(u.getValue());
            boolean levels = !u.getKey().equals("Sharpened Swords") && !u.getKey().equals("Heal Pool") && !u.getKey().equals("Dragon Buff");
            if (levels) out.append(' ').append(Gens.roman(level));
        }
        return out.toString();
    }
}
