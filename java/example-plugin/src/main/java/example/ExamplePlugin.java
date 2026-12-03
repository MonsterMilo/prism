package example;

import prism.api.Plugin;
import prism.api.PluginContext;
import prism.api.alert.AlertKind;
import prism.api.alert.Route;
import prism.api.chat.Style;
import prism.api.command.Command;
import prism.api.hud.Anchor;
import prism.api.hud.Canvas;
import prism.api.hud.HudPiece;
import prism.api.hud.Palette;
import prism.api.event.ChatReceiveEvent;
import prism.api.event.ConnectEvent;
import prism.api.event.KeyEvent;
import prism.api.event.TickEvent;
import prism.api.settings.Section;
import prism.api.settings.Setting;
import prism.api.game.LocalPlayer;
import prism.api.game.Player;
import prism.api.game.World;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Says hello, counts ticks, adds a timer to the HUD (J hides it), alerts when you join a server,
 * counts chat messages, adds {@code /example} and {@code /nearby} commands and has a few settings.
 */
public class ExamplePlugin implements Plugin {
    private int ticks, messages;

    @Override
    public void onEnable(PluginContext ctx) {
        ctx.game().say("Hello from §fExample");   // say() starts the line with [Prism]; see Style for the colours
        ctx.events().on(TickEvent.class, e -> ticks++);
        Section hud = ctx.settings().section("hud", "HUD label").describe("The timer on screen (move it with Edit HUD)");
        Setting<Boolean> show = hud.toggle("show", "Show", true);
        Setting<Integer> color = hud.color("color", "Colour", 0xFF8A93A6).describe("Colour of the seconds");
        Section chat = ctx.settings().section("chat", "Chat");
        chat.button("reset", "Reset counters", () -> {
            ticks = 0;
            messages = 0;
            ctx.game().say("Counters reset");
        });

        // A HUD piece: the player moves, resizes and hides it in the HUD editor (/prism hud)
        ctx.hud().add("timer", "Example timer", Anchor.BOTTOM_RIGHT, 4, 4, new HudPiece() {
            private static final float SIZE = 7, PAD = 4;

            private String seconds() { return (ticks / 20) + "s"; }

            @Override
            public float width(Canvas c, boolean example) {
                if (!show.get() && !example) return 0;
                return PAD * 2 + c.textWidth("Prism ", SIZE, true) + c.textWidth(seconds(), SIZE, false);
            }

            @Override
            public float height(Canvas c, boolean example) { return c.lineHeight(SIZE) + PAD * 2; }

            @Override
            public void draw(Canvas c, boolean example) {
                Palette p = c.palette();
                float w = width(c, true), h = height(c, true);
                c.shadow(0, 0, w, h, 5, 6, p.shadow());
                c.round(0, 0, w, h, 5, p.card());
                float x = c.text("Prism ", PAD, PAD, SIZE, p.accent(), true);
                c.text(seconds(), PAD + x, PAD, SIZE, color.get(), false);
            }
        });
        // An alert: the player picks where it goes (card, chat, sound, party chat) in the Alerts table
        AlertKind joined = ctx.alerts().kind("joined", "Joined", 0xFF55FFFF, Route.CARD, Route.CHAT);
        ctx.events().on(ConnectEvent.class, e -> joined.send(null, e.address()));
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
                    call.reply("Hello, §f" + name + "§7! §e" + messages + " §7chat messages in §e" + (ticks / 20) + "s"
                            + Style.source("Example " + ctx.info().version()));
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
            for (int i = 0; i < others.size(); i++) {
                Player p = others.get(i);
                // ctx.game().name() gives the name in its team colour
                call.reply(Style.row(String.format("%s%s§e%.0f §7blocks, §e%.0f §7hp", ctx.game().name(p.name()), Style.DASH,
                        p.distanceTo(me), p.health()), i == others.size() - 1));
            }
        });
    }
}
