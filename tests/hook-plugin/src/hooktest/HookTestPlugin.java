package hooktest;

import prism.api.Plugin;
import prism.api.PluginContext;
import prism.api.command.Command;
import prism.api.settings.Section;
import prism.api.settings.Setting;
import prism.api.event.ChatReceiveEvent;
import prism.api.event.ChatSendEvent;
import prism.api.event.ConnectEvent;
import prism.api.event.DisconnectEvent;
import prism.api.event.KeyEvent;
import prism.api.event.PacketReceiveEvent;
import prism.api.event.PacketSendEvent;
import prism.api.event.MouseButtonEvent;
import prism.api.event.RenderOverlayEvent;
import prism.api.event.RenderWorldEvent;
import prism.api.event.TickEvent;

/** Test plugin: counts every hook event, blocks key A, reports once a second. */
public class HookTestPlugin implements Plugin {
    int ticks, overlays, worlds;

    enum Mode {
        FAST, SLOW;

        @Override
        public String toString() { return this == FAST ? "Fast" : "Slow"; }
    }

    @Override
    public void onEnable(PluginContext ctx) {
        ctx.events().on(TickEvent.class, e -> ticks++);
        ctx.events().on(RenderOverlayEvent.class, e -> {
            overlays++;
            ctx.game().draw().rect(0, 0, 10, 10, 0x80000000);
            if (overlays == 1) ctx.log().info("overlay size " + e.width() + "x" + e.height() + " pt " + e.partialTicks());
        });
        ctx.events().on(RenderWorldEvent.class, e -> worlds++);
        ctx.events().on(KeyEvent.class, e -> {
            ctx.log().info("key event " + e.key() + " " + e.pressed());
            if (e.key() == 30) e.cancel();
        });
        ctx.events().on(MouseButtonEvent.class, e -> ctx.log().info("mouse event " + e.button() + " " + e.pressed()));
        ClassLoader game = ctx.game().classLoader();
        ctx.log().info("enabled, connected=" + ctx.network().connected() + " server=" + ctx.network().serverAddress());
        ctx.events().on(ConnectEvent.class, e -> {
            ctx.log().info("connect event " + e.address() + " connected=" + ctx.network().connected());
            try {
                ctx.network().send(game.loadClass("net.minecraft.network.play.client.C01PacketChatMessage")
                        .getConstructor(String.class).newInstance("hello from plugin"));
                ctx.network().receive(game.loadClass("net.minecraft.network.play.server.S02PacketChat")
                        .getConstructor(String.class).newInstance("injected"));
            } catch (Exception ex) {
                ctx.log().error("send failed", ex);
            }
        });
        ctx.events().on(DisconnectEvent.class, e -> ctx.log().info("disconnect event " + e.address()));
        ctx.events().on(PacketReceiveEvent.class, e -> {
            String text = text(e.packet(), "getText");
            ctx.log().info("recv " + e.name() + " " + text);
            if (text.equals("secret")) e.cancel();
            if (text.equals("hello")) {
                try {
                    e.replace(e.packet().getClass().getConstructor(String.class).newInstance("replaced"));
                } catch (Exception ex) {
                    ctx.log().error("replace failed", ex);
                }
            }
        });
        ctx.events().on(PacketSendEvent.class, e -> {
            String msg = text(e.packet(), "getMessage");
            ctx.log().info("send " + e.name() + " " + msg);
            if (msg.equals("/blocked")) e.cancel();
        });
        ctx.commands().register(Command.builder("hello").alias("hey").description("Says hello").usage("<words...>")
                .executes(call -> {
                    call.arg(0);   // usage error without arguments
                    call.reply("Hello " + String.join("|", call.args()) + " (as " + call.label() + ")");
                }).build());
        ctx.commands().register("fail", "Always fails", call -> { throw new RuntimeException("boom"); });
        ctx.commands().register("relay", "Sends /hello raw to the server", call -> ctx.game().sendChat("/hello raw"));
        ctx.events().on(ChatSendEvent.class, e -> {
            ctx.log().info("chat send " + e.message());
            if (e.message().equals("censor me")) e.setMessage("censored");
        });
        ctx.events().on(ChatReceiveEvent.class, e -> {
            ctx.log().info("chat recv " + e.type() + " " + e.message() + " | " + e.formatted() + " on " + Thread.currentThread().getName());
            if (e.message().contains("spam")) e.cancel();
            if (e.message().equals("replace me")) e.replace("§breplaced");
        });
        Section gen = ctx.settings().section("general", "General").describe("Test settings");
        Setting<Boolean> flag = gen.toggle("flag", "Flag", true).describe("A toggle");
        Setting<Double> speed = gen.slider("speed", "Speed", 1.0, 0.5, 4.0, 0.25);
        Setting<Integer> count = gen.slider("count", "Count", 3, 1, 10);
        Setting<Mode> mode = gen.choice("mode", "Mode", Mode.FAST);
        Setting<String> name = gen.text("name", "Name", "steve");
        Setting<Integer> bind = gen.key("bind", "Bind", 54);
        Setting<Integer> color = gen.color("color", "Colour", 0xFFB37DFF);
        gen.button("ping", "Ping", () -> ctx.log().info("button pressed on " + Thread.currentThread().getName()));
        for (Setting<?> st : ctx.settings().all()) st.onChange(v -> ctx.log().info("setting " + st.key() + " = " + v));
        ctx.log().info("settings at enable speed=" + speed.get() + " mode=" + mode.get() + " count=" + count.get()
                + " flag=" + flag.get() + " name=" + name.get() + " bind=" + bind.get() + " color=" + Integer.toHexString(color.get()));
        ctx.scheduler().every(1000, () -> ctx.log().info("counts tick=" + ticks + " overlay=" + overlays + " world=" + worlds));
    }

    private static String text(Object packet, String getter) {
        try {
            return String.valueOf(packet.getClass().getMethod(getter).invoke(packet));
        } catch (Exception e) {
            return "";
        }
    }
}
