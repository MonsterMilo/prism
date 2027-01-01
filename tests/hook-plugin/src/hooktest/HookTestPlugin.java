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
            ctx.game().draw().text("§dHook", 2, 2, 0xFFFFFFFF);
            if (overlays == 1) ctx.log().info("overlay size " + e.width() + "x" + e.height() + " pt " + e.partialTicks());
        });
        ctx.events().on(RenderWorldEvent.class, e -> worlds++);
        // a HUD piece: measured with the canvas, drawn by Prism after the game's HUD
        ctx.hud().add("probe", "Probe", prism.api.hud.Anchor.TOP_LEFT, 4, 4, new prism.api.hud.HudPiece() {
            private int draws;

            @Override public float width(prism.api.hud.Canvas c, boolean example) { return 20 + c.textWidth("probe", 6, false) * 0; }

            @Override public float height(prism.api.hud.Canvas c, boolean example) { return 10; }

            @Override
            public void draw(prism.api.hud.Canvas c, boolean example) {
                c.round(0, 0, 20, 10, 3, c.palette().card());
                if (draws++ == 0) ctx.log().info("hud piece drawn" + (example ? " (example)" : ""));
            }
        });
        ctx.events().on(KeyEvent.class, e -> {
            ctx.log().info("key event " + e.key() + " " + e.pressed());
            if (e.key() == 30) e.cancel();
        });
        ctx.events().on(MouseButtonEvent.class, e -> ctx.log().info("mouse event " + e.button() + " " + e.pressed()));
        // mistakes a plugin can make: refused, or kept away from the game
        try {
            ctx.events().on(null, e -> {});
        } catch (NullPointerException e) {
            ctx.log().info("on(null) refused");
        }
        try {
            ctx.events().post(new TickEvent());
        } catch (IllegalArgumentException e) {
            ctx.log().info("fake event refused");
        }
        ctx.events().on(TickEvent.class, e -> {
            throw new IllegalStateException("broken handler");
        });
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
            // a book opened (MC|BOpen): the held book's pages, read on the client thread before the server's next packets
            if (e.name().equals("S3FPacketCustomPayload")) ctx.scheduler().runOnClientThread(() -> {
                prism.api.game.LocalPlayer me = ctx.game().player();
                prism.api.game.Item held = me == null ? null : me.heldItem();
                if (held != null && held.id().endsWith("written_book")) ctx.log().info("data book " + held.pages());
            });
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
        ctx.commands().register("buttons", "Says a line with two buttons", call -> ctx.game().say("Pick one", "§7the line",
                prism.api.chat.Button.of("§a[Yes]", "§7Click for yes", "/hello yes"), prism.api.chat.Button.of("§c[No]", null, "/hello no")));
        ctx.commands().register("relay", "Sends /hello raw to the server", call -> ctx.game().sendChat("/hello raw"));
        ctx.commands().register("autopc", "Sends its words to party chat", call -> ctx.game().sendChat("/pc " + String.join(" ", call.args())));
        ctx.commands().register("gamedata", "Logs what the game data API sees", call -> {
            try {   // the game's own names, the same code on every client
                prism.api.Game g = ctx.game();
                Class<?> mc = g.gameClass("net.minecraft.client.Minecraft", "ave");
                Object inst = g.method(mc, "getMinecraft", "func_71410_x", "A").invoke(null);
                Object p = g.field(mc, "thePlayer", "field_71439_g", "h").get(inst);
                long props = System.getProperties().keySet().stream().filter(k -> String.valueOf(k).startsWith("prism.hook.")).count();
                ctx.log().info("data hook props " + props);
                ctx.log().info("data names " + g.mappings() + " " + (p != null) + " " + (g.gameClass("net.minecraft.client.Minecraft", null) == mc));
            } catch (Exception e) {
                ctx.log().error("data names failed", e);
            }
            prism.api.game.LocalPlayer me = ctx.game().player();
            ctx.log().info("data me " + (me == null ? "null" : me.name() + " " + me.uuid() + " at " + me.x() + "," + me.y() + "," + me.z()
                    + " health=" + me.health() + "/" + me.maxHealth() + " food=" + me.food() + " xp=" + me.xpLevel()
                    + " slot=" + me.hotbarSlot() + " mode=" + me.gameMode() + " held=" + me.heldItem() + " team=" + team(me.team())));
            prism.api.game.World w = ctx.game().world();
            if (w != null) {
                ctx.log().info("data world dim=" + w.dimension() + " time=" + w.time() + " players=" + w.players().size());
                for (prism.api.game.Player p : w.players()) {
                    ctx.log().info("data player " + p.name() + " team=" + team(p.team()) + " sneaking=" + p.sneaking()
                            + " health=" + p.health() + " held=" + p.heldItem() + " armor=" + p.armor()
                            + String.format(" dist=%.1f", p.distanceTo(me)));
                }
                StringBuilder ents = new StringBuilder();
                for (prism.api.game.Entity e : w.entities()) {
                    ents.append(e.type());
                    if (!e.customName().isEmpty()) ents.append("[").append(e.customName()).append("]");
                    if (e.item() != null) ents.append("[").append(e.item()).append("]");
                    if (e instanceof prism.api.game.Player) ents.append("[").append(((prism.api.game.Player) e).name())
                            .append(((prism.api.game.Player) e).inTabList() ? " listed" : " unlisted")
                                    .append(((prism.api.game.Player) e).npc() ? " npc" : "").append("]");
                    ents.append(" ");
                }
                ctx.log().info("data entities " + ents);
                ctx.log().info("data blocks " + w.blockAt(10, 64, 0) + " | " + w.blockAt(0, 0, 0));
                java.util.List<prism.api.game.Item> inv = me.inventory();
                ctx.log().info("data inventory size=" + inv.size() + " 0=" + inv.get(0) + " 2=" + inv.get(2) + " 35=" + inv.get(35) + " 1=" + inv.get(1));
                prism.api.game.Player alice = w.player("alice");
                if (alice != null && alice.heldItem() != null) {
                    prism.api.game.Item i = alice.heldItem();
                    ctx.log().info("data item " + i.id() + " name=" + i.name() + " enchanted=" + i.enchanted() + " lore=" + i.lore());
                }
            }
            StringBuilder tab = new StringBuilder();
            for (prism.api.game.TabEntry t : ctx.game().tabList()) tab.append(t.displayName()).append(' ').append(t.ping()).append(" | ");
            ctx.log().info("data tab " + tab);
            prism.api.game.Sidebar side = ctx.game().sidebar();
            ctx.log().info("data sidebar " + (side == null ? "null" : side.title() + " " + side.lines()));
            prism.api.game.World snapshot = w;
            Thread other = new Thread(() -> {
                try {
                    ctx.game().player();
                    ctx.log().info("data off-thread allowed");
                } catch (IllegalStateException ex) {
                    try {
                        if (snapshot != null) snapshot.blockAt(10, 64, 0);
                        ctx.log().info("data off-thread blocks allowed");
                    } catch (IllegalStateException ex2) {
                        ctx.log().info("data off-thread refused");
                    }
                }
            });
            other.start();
        });
        // tab list: a column with one cell, and a sort that puts Tester before Alice in their team
        ctx.commands().register("tabcol", "Adds or removes a tab column", call -> {
            prism.api.tab.TabColumn col = ctx.tab().column("probe", "Probe");
            if (!call.args().isEmpty()) {
                col.remove();
                ctx.tab().sortBy(null);
                ctx.log().info("tab column removed");
                return;
            }
            java.util.UUID tester = null;
            for (prism.api.game.TabEntry t : ctx.game().tabList()) {
                if (t.displayName().contains("Bob")) col.set(t.uuid(), "§a42");
                if (t.displayName().contains("Tester")) tester = t.uuid();
            }
            java.util.UUID first = tester;
            ctx.tab().sortBy(id -> id.equals(first) ? 10 : Double.NaN);
            ctx.log().info("tab column set");
        });
        // tab list rows: only Bob, a line, someone the server doesn't list (with and without a text), and Tester
        ctx.commands().register("tabrows", "Shows a few tab rows", call -> {
            if (!call.args().isEmpty()) {
                ctx.tab().rows(null);
                ctx.tab().header(null);
                ctx.tab().title("");
                ctx.tab().ping(true);
                ctx.log().info("tab rows gone");
                return;
            }
            prism.api.game.TabEntry bob = ctx.game().tabEntry("Bob");
            ctx.tab().rows(java.util.Arrays.asList(prism.api.tab.TabRow.player(bob.uuid()), prism.api.tab.TabRow.line("§7Opponents"),
                    prism.api.tab.TabRow.player(new java.util.UUID(1, 2), "§8Gone"), prism.api.tab.TabRow.player(new java.util.UUID(3, 4)),
                    prism.api.tab.TabRow.player(ctx.game().tabEntry("Tester").uuid(), "§aYou")));
            ctx.tab().header("§fOne\n§fTwo");
            ctx.tab().title("§eTitle");
            ctx.log().info("tab rows set nobody=" + ctx.game().tabEntry("Nobody") + " below=" + new java.util.TreeMap<>(ctx.game().belowNames()));
        });
        // Controls: turning, the hotbar, using, clicking an NPC, and a server menu kept off the screen
        ctx.commands().register("ctl", "Tries the controls", call -> {
            prism.api.game.Controls c = ctx.game().controls();
            String what = call.args().isEmpty() ? "" : call.args().get(0);
            if (c == null) { ctx.log().info("ctl none"); return; }
            switch (what) {
                case "turn":
                    long t0 = System.currentTimeMillis();
                    c.turn(Float.parseFloat(call.args().get(1)), Float.parseFloat(call.args().get(2)), 150).thenAccept(done -> {
                        prism.api.game.LocalPlayer me = ctx.game().player();
                        ctx.log().info(String.format(java.util.Locale.ROOT, "ctl turned %s yaw=%.1f pitch=%.1f after>=%s",
                                done, Math.round(me.yaw() * 10) / 10f + 0f, Math.round(me.pitch() * 10) / 10f + 0f,
                                System.currentTimeMillis() - t0 >= 140));
                    });
                    break;
                case "stop":
                    c.turn(10, 0, 5000).thenAccept(done -> ctx.log().info("ctl long turn " + done));
                    ctx.scheduler().later(200, c::stopTurn);
                    break;
                case "slot":
                    ctx.game().player();   // read earlier in the same tick
                    ctx.log().info("ctl slot " + c.selectSlot(4) + " now " + ctx.game().player().hotbarSlot());
                    break;
                case "use":
                    ctx.log().info("ctl use " + c.useItem());
                    break;
                case "npc":
                    for (prism.api.game.Player p : ctx.game().world().players()) {
                        if (!"x8f2ka91".equals(p.name())) continue;
                        ctx.log().info("ctl interact " + c.interact(p) + " attack " + c.attack(p) + " id " + p.entityId());
                    }
                    break;
                case "menu":
                    c.takeNextMenu(5000, menu -> {
                        ctx.log().info("ctl menu " + menu.windowId() + " " + menu.title() + " " + menu.size());
                        ctx.scheduler().later(300, () -> {
                            prism.api.game.Item sel = menu.item(11), rnd = menu.item(15);
                            ctx.log().info("ctl items " + (sel == null ? null : sel.name()) + " / " + (rnd == null ? null : rnd.id())
                                    + " / " + menu.item(0) + " changed=" + (menu.changedAt() > 0));
                            ctx.log().info("ctl click " + menu.click(11));
                            ctx.scheduler().later(300, () -> ctx.log().info("ctl closed " + menu.closed() + " click " + menu.click(11)));
                        });
                    });
                    ctx.log().info("ctl waiting for a menu");
                    break;
                default:
                    ctx.log().info("ctl ?");
            }
        });
        ctx.commands().register("loc", "Logs Hypixel's location", call -> ctx.log().info("loc " + ctx.hypixel().connected() + " " + ctx.hypixel().location()));
        ctx.events().on(ChatSendEvent.class, e -> {
            ctx.log().info("chat send " + e.message());
            if (e.message().equals("censor me")) e.setMessage("censored");
        });
        ctx.events().on(ChatReceiveEvent.class, e -> {
            ctx.log().info("chat recv " + e.type() + " " + e.message() + " | " + e.formatted() + " on " + Thread.currentThread().getName());
            if (e.byPrism()) ctx.log().info("chat by prism " + e.message());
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
        gen.picks("cols", "Test picks", 2, java.util.Arrays.asList("Alpha"), "Alpha", "Beta", "Gamma");
        // live picks: options set while running (like party members); a pick stays when it's no longer an option
        Setting<java.util.List<String>> live = gen.livePicks("live", "Live picks", 3);
        live.options(java.util.Arrays.asList("Kai", "Jake"));
        ctx.commands().register("liveopts", "Sets the live picks' options", call -> {
            live.options(call.args());
            ctx.log().info("live options " + live.options());
        });
        gen.button("ping", "Ping", () -> ctx.log().info("button pressed on " + Thread.currentThread().getName()));
        // alerts: two kinds; /alert sends a few (two about the same player share a card)
        prism.api.alert.AlertKind probe = ctx.alerts().kind("probe", "Probe", 0xFFFF5555,
                prism.api.alert.Route.CARD, prism.api.alert.Route.CHAT, prism.api.alert.Route.SOUND);
        prism.api.alert.AlertKind loud = ctx.alerts().kind("loud", "Loud", 0xFFFFAA00, prism.api.alert.Route.PARTY, prism.api.alert.Route.CARD)
                .priority(5).sound("random.orb", 1.5f);
        try {
            ctx.settings().section("alerts", "Mine");
        } catch (IllegalStateException e) {
            ctx.log().info("alerts section refused");
        }
        ctx.commands().register("alert", "Sends test alerts", call -> {
            probe.send("Steve", "first");
            loud.alert().player("steve").text("§lparty").send();
            probe.alert().text("no player").chat("§eown line").send();
            ctx.log().info("alert routes probe chat=" + probe.on(prism.api.alert.Route.CHAT) + " party=" + probe.on(prism.api.alert.Route.PARTY));
        });
        // sources: a local stand-in API with a key in the query string
        String port = System.getProperty("hooktest.port", "1");
        prism.api.source.Source local = ctx.sources().source("local", "Local", "Test data", "127.0.0.1:" + port).key("?key").test("/check");
        try {
            ctx.sources().source("local", "Local", "Test data", "evil.example");
        } catch (IllegalArgumentException e) {
            ctx.log().info("source host change refused");
        }
        ctx.commands().register("src", "Asks the local source", call -> local.get("/data?x=1").thenAccept(r ->
                ctx.log().info("src " + r.status() + " " + r.body().trim() + " " + r.error() + " on " + Thread.currentThread().getName())));
        for (Setting<?> st : ctx.settings().all()) st.onChange(v -> ctx.log().info("setting " + st.key() + " = " + v));
        ctx.log().info("settings at enable speed=" + speed.get() + " mode=" + mode.get() + " count=" + count.get()
                + " flag=" + flag.get() + " name=" + name.get() + " bind=" + bind.get() + " color=" + Integer.toHexString(color.get()));
        ctx.scheduler().every(1000, () -> ctx.log().info("counts tick=" + ticks + " overlay=" + overlays + " world=" + worlds));
    }

    private static String team(prism.api.game.Team t) { return t == null ? "none" : t.name() + "/" + t.color(); }

    private static String text(Object packet, String getter) {
        try {
            return String.valueOf(packet.getClass().getMethod(getter).invoke(packet));
        } catch (Exception e) {
            return "";
        }
    }
}
