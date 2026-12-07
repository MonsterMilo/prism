package prism.builtin.helpers;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import prism.api.PluginContext;
import prism.api.Subscription;
import prism.api.event.ContainerClickEvent;
import prism.api.event.ContainerDrawEvent;
import prism.api.game.Item;
import prism.api.game.LocalPlayer;
import prism.api.screen.Container;
import prism.api.settings.Section;
import prism.api.settings.Setting;

/**
 * The Item Shop and Upgrades menus: what you can't afford is dimmed, what you already have is
 * marked green, and a left click is sent as a middle click so the item never lands on your cursor.
 * An item's lore says whether you can afford it ("You don't have enough Iron!"); when it doesn't,
 * its "Cost: 4 Iron" line is checked against your inventory.
 */
final class Shop {
    private static final int DIM = 0xB0101014, OWNED = 0x6055FF55;
    private static final Pattern COST = Pattern.compile("Cost: (\\d+) (Iron|Gold|Diamonds?|Emeralds?)", Pattern.CASE_INSENSITIVE);

    private Setting<Boolean> helper, middle;
    private Subscription drawn, clicked;
    private PluginContext ctx;
    private java.util.function.BooleanSupplier inBedWars = () -> true;

    void settings(Section s) {
        helper = s.toggle("helper", "Shop helper", true).describe("Dims what you can't afford, marks what you have");
        middle = s.toggle("middle", "Middle-click in shops", false).describe("Clicks never pick up the item");
    }

    /** Only in a Bed Wars game: other games have menus named "... Shop" too. */
    void enable(PluginContext ctx, java.util.function.BooleanSupplier inBedWars) {
        this.ctx = ctx;
        this.inBedWars = inBedWars;
        drawn = ctx.events().on(ContainerDrawEvent.class, this::draw);
        clicked = ctx.events().on(ContainerClickEvent.class, e -> {
            if (!middle.get() || !shop(e.container()) || !this.inBedWars.getAsBoolean()) return;
            if (e.button() == 0 && e.mode() == 0 && e.slot() >= 0 && e.slot() < e.container().size()) e.middleClick();
        });
    }

    void disable() {
        if (drawn != null) drawn.cancel();
        if (clicked != null) clicked.cancel();
    }

    /** Bed Wars' shop and upgrade menus. */
    static boolean shop(Container c) {
        String t = Gens.plain(c.title());
        return t.equals("Item Shop") || t.equals("Quick Buy") || t.equals("Upgrades & Traps") || t.endsWith(" Shop");
    }

    private void draw(ContainerDrawEvent e) {
        Container c = e.container();
        if (!helper.get() || !shop(c) || !inBedWars.getAsBoolean()) return;
        LocalPlayer me = ctx.game().player();
        int[] have = me == null ? new int[4] : resources(me.inventory());
        for (int i = 0; i < c.size(); i++) {
            Item item = c.item(i);
            if (item == null) continue;
            int state = state(item.lore(), have);
            if (state < 0) e.tint(i, DIM);
            else if (state > 1) e.tint(i, OWNED);
        }
    }

    /**
     * -1 can't afford, 0 not for sale (a border, a category), 1 can afford, 2 already have or maxed.
     * The "Cost:" lines are checked against what you have now; Hypixel's own "Click to purchase!" or
     * "You don't have enough" is only used without one, because it's written when the menu opens and
     * stays the same while resources come in (a teammate's drop, a kill's loot) or go.
     */
    static int state(List<String> lore, int[] have) {
        int cost = 0, said = 0;
        for (String raw : lore) {
            String line = Gens.plain(raw);
            String low = line.toLowerCase(Locale.ROOT);
            if (low.equals("unlocked") || low.contains("maxed") || low.startsWith("you already")) return 2;
            if (low.contains("don't have enough") || low.contains("do not have enough")) said = -1;
            else if (low.contains("click to purchase") || low.contains("click to buy")) said = 1;
            Matcher m = COST.matcher(line);
            if (m.find() && cost >= 0) cost = have[kind(m.group(2))] < Integer.parseInt(m.group(1)) ? -1 : 1;
        }
        return cost != 0 ? cost : said;
    }

    private static int kind(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.startsWith("iron") ? 0 : n.startsWith("gold") ? 1 : n.startsWith("diamond") ? 2 : 3;
    }

    /** Iron, gold, diamonds and emeralds in your inventory. */
    static int[] resources(List<Item> inventory) {
        int[] out = new int[4];
        for (Item i : inventory) {
            if (i == null) continue;
            switch (i.id()) {
                case "minecraft:iron_ingot": out[0] += i.count(); break;
                case "minecraft:gold_ingot": out[1] += i.count(); break;
                case "minecraft:diamond": out[2] += i.count(); break;
                case "minecraft:emerald": out[3] += i.count(); break;
                default: break;
            }
        }
        return out;
    }
}
