package prism.builtin.helpers;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import prism.api.game.Effect;
import prism.api.game.Item;
import prism.api.game.LocalPlayer;

/**
 * Your effects with time left: Speed, Jump Boost, Invisibility, Mining Fatigue (a trap's), and Magic
 * Milk (30 s from drinking it, which empties its slot; "Your Magic Milk wore off!" ends it).
 */
final class Effects {
    static final int WARN_S = 5;
    private static final long MILK_MS = 30_000, DRINK_MS = 4_000;
    private static final Map<String, String> SHOWN = new LinkedHashMap<>();

    static {
        SHOWN.put("speed", "§bSpeed");
        SHOWN.put("jump_boost", "§aJump");
        SHOWN.put("invisibility", "§7Invis");
        SHOWN.put("mining_fatigue", "§cFatigue");
    }

    private long milkUntil, usedAt;
    private int milkSlot = -1;
    private String held;
    /** Effects already warned about (each once, as it runs out). */
    private final Set<String> warned = new HashSet<>();
    private boolean running;

    void start() {
        running = true;
        milkUntil = 0;
        warned.clear();
    }

    void stop() {
        running = false;
        milkUntil = 0;
        held = null;
    }

    /** You pressed use (right mouse). */
    void used(long now) { usedAt = now; }

    void chat(String line) {
        if (line.equals("Your Magic Milk wore off!")) milkUntil = 0;
    }

    /** Each tick: the milk's slot emptying after you used it starts the 30 s. */
    void tick(LocalPlayer me, long now) {
        if (!running || me == null) return;
        int slot = me.hotbarSlot();
        List<Item> inv = me.inventory();
        Item item = slot >= 0 && slot < inv.size() ? inv.get(slot) : null;
        String id = item == null ? null : item.id();
        if (slot == milkSlot && "minecraft:milk_bucket".equals(held) && !"minecraft:milk_bucket".equals(id)
                && now - usedAt < DRINK_MS) {
            milkUntil = now + MILK_MS;
            warned.remove("milk");
        }
        milkSlot = slot;
        held = id;
    }

    /**
     * "Speed 0:23 · Milk 18s" for the strip, or null. {@code warn} gets the names of effects that
     * just reached {@link #WARN_S} seconds left.
     */
    String line(LocalPlayer me, long now, java.util.function.Consumer<String> warn) {
        if (!running) return null;
        StringBuilder out = new StringBuilder();
        if (me != null) for (Effect e : me.effects()) {
            String label = SHOWN.get(e.id());
            if (label == null) continue;
            int s = e.seconds();
            if (s > 3600) continue;   // a map's own endless effect
            check(e.id(), label, s, warn);
            append(out, label + (e.amplifier() > 0 ? " " + Gens.roman(e.amplifier() + 1) : ""), s);
        }
        if (milkUntil > now) {
            int s = (int) ((milkUntil - now + 999) / 1000);
            check("milk", "§fMagic Milk", s, warn);
            append(out, "§fMilk", s);
        }
        return out.length() == 0 ? null : out.toString();
    }

    private void check(String id, String label, int seconds, java.util.function.Consumer<String> warn) {
        if (seconds > WARN_S) warned.remove(id);
        else if (warned.add(id)) warn.accept(Gens.plain(label));
    }

    private static void append(StringBuilder out, String label, int seconds) {
        if (out.length() > 0) out.append(" §8· ");
        String time = seconds >= 60 ? Clock.time(seconds) : seconds + "s";
        out.append(label).append(' ').append(seconds <= WARN_S ? "§e§l" : "§f").append(time).append("§r");
    }
}
