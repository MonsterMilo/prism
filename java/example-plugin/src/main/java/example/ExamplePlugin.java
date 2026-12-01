package example;

import prism.api.Draw;
import prism.api.Plugin;
import prism.api.PluginContext;
import prism.api.command.Command;
import prism.api.event.ChatReceiveEvent;
import prism.api.event.ConnectEvent;
import prism.api.event.KeyEvent;
import prism.api.event.RenderOverlayEvent;
import prism.api.event.TickEvent;
import prism.api.settings.Section;
import prism.api.settings.Setting;
import prism.api.game.LocalPlayer;
import prism.api.game.Player;
import prism.api.game.Team;
import prism.api.game.World;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Says hello, counts ticks, draws a small label on the HUD (J hides it), says which server
 * you joined, counts chat messages, adds {@code /example} and {@code /nearby} commands and has a few settings.
 */
public class ExamplePlugin implements Plugin {
    private int ticks, messages;

    enum Corner {
        TOP_LEFT("Top left"), TOP_RIGHT("Top right"), BOTTOM_LEFT("Bottom left"), BOTTOM_RIGHT("Bottom right");

        private final String label;

        Corner(String label) { this.label = label; }

        @Override
        public String toString() { return label; }
    }

    @Override
    public void onEnable(PluginContext ctx) {
        ctx.game().chat("§d[Example] §fHello!");
        ctx.events().on(TickEvent.class, e -> ticks++);
        Section hud = ctx.settings().section("hud", "HUD label").describe("The timer in the corner of the screen");
        Setting<Boolean> show = hud.toggle("show", "Show", true);
        Setting<Corner> corner = hud.choice("corner", "Corner", Corner.BOTTOM_RIGHT);
        Setting<Integer> color = hud.color("color", "Colour", 0xFFFFFFFF).describe("Colour of the seconds");
        Section chat = ctx.settings().section("chat", "Chat");
        Setting<Boolean> announce = chat.toggle("announce", "Say which server you joined", true);
        chat.button("reset", "Reset counters", () -> {
            ticks = 0;
            messages = 0;
            ctx.game().chat("§d[Example] §fCounters reset");
        });

        ctx.events().on(RenderOverlayEvent.class, e -> {
            if (!show.get()) return;
            Draw d = ctx.game().draw();
            String label = "§dPrism §r" + (ticks / 20) + "s";
            int w = d.textWidth(label), h = d.fontHeight();
            Corner c = corner.get();
            int x = c == Corner.TOP_LEFT || c == Corner.BOTTOM_LEFT ? 4 : e.width() - w - 4;
            int y = c == Corner.TOP_LEFT || c == Corner.TOP_RIGHT ? 4 : e.height() - h - 4;
            d.text(label, x, y, color.get());
        });
        ctx.events().on(ConnectEvent.class, e -> {
            if (announce.get()) ctx.game().chat("§d[Example] §fConnected to " + e.address());
        });
        // J (key code 36) while playing hides or shows the label
        ctx.events().on(KeyEvent.class, e -> {
            if (e.pressed() && e.key() == 36) show.set(!show.get());
        });
        ctx.events().on(ChatReceiveEvent.class, e -> {
            if (e.type() != ChatReceiveEvent.Type.ACTION_BAR) messages++;
        });
        ctx.commands().register(Command.builder("example")
                .description("Says hello")
                .usage("[name]")
                .executes(call -> {
                    String name = call.args().isEmpty() ? "you" : call.rawArgs();
                    call.reply("Hello, " + name + "! " + messages + " chat messages in " + (ticks / 20) + "s. (Example "
                            + ctx.info().version() + ")");
                })
                .build());
        ctx.commands().register("nearby", "Lists the players near you", call -> {
            LocalPlayer me = ctx.game().player();
            World world = ctx.game().world();
            if (me == null || world == null) {
                call.reply("You're not in a world.");
                return;
            }
            List<Player> others = new ArrayList<>(world.players());
            others.removeIf(p -> p.uuid().equals(me.uuid()) || p.npc());   // not you, not the server's NPCs
            others.sort(Comparator.comparingDouble(p -> p.distanceTo(me)));
            if (others.isEmpty()) call.reply("Nobody nearby.");
            for (Player p : others) {
                Team t = p.team();
                String code = t != null && t.color() != 0 ? "§" + t.color() : "§f";
                call.reply(String.format("%s%s §7%.0f blocks, %.0f hp", code, p.name(), p.distanceTo(me), p.health()));
            }
        });
    }
}
