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

/**
 * Says hello, counts ticks, draws a small label on the HUD, logs key presses, says which server
 * you joined, counts chat messages, adds a {@code /example} command and has a few settings.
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
        ctx.events().on(KeyEvent.class, e -> {
            if (e.pressed()) ctx.log().info("key " + e.key());
        });
        ctx.events().on(ChatReceiveEvent.class, e -> {
            if (e.type() != ChatReceiveEvent.Type.ACTION_BAR) messages++;
        });
        ctx.commands().register(Command.builder("example")
                .description("Says hello")
                .usage("[name]")
                .executes(call -> {
                    String name = call.args().isEmpty() ? "you" : call.rawArgs();
                    call.reply("Hello, " + name + "! " + messages + " chat messages in " + (ticks / 20) + "s.");
                })
                .build());
    }
}
