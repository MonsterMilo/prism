package net.minecraft.client;

import java.util.ArrayDeque;
import java.util.Queue;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiIngame;
import net.minecraft.client.renderer.EntityRenderer;
import net.minecraft.client.settings.KeyBinding;

/** Stand-in with the same names Lunar uses (MCP), for testing the agent and core. */
public class Minecraft {
    private static Minecraft theMinecraft;
    public GuiIngame ingameGUI;
    public net.minecraft.client.gui.GuiScreen currentScreen;

    public void displayGuiScreen(net.minecraft.client.gui.GuiScreen screen) {
        if (currentScreen != null) currentScreen.onGuiClosed();
        currentScreen = screen;
        if (screen != null) screen.setWorldAndResolution(this, 427, 240);
        System.out.println("GAME SCREEN " + (screen == null ? "null" : screen.getClass().getName()));
    }

    private int holdFrames;

    private static String readFlag(String name) {
        java.io.File f = new java.io.File(System.getProperty("fake.net", "/nonexistent"), name);
        if (!f.exists()) return null;
        try {
            String s = new String(java.nio.file.Files.readAllBytes(f.toPath()), java.nio.charset.StandardCharsets.UTF_8);
            f.delete();
            return s;
        } catch (java.io.IOException e) {
            throw new RuntimeException(e);
        }
    }

    /** Stand-in for the player's mouse and keyboard on screens, driven by flag files from the test. */
    private void screenInput() throws java.io.IOException {
        String typed = readFlag("type");   // lines typed into the chat box, Enter after each
        if (typed != null) {
            for (String line : typed.split("\n")) {
                if (line.isEmpty()) continue;
                net.minecraft.client.gui.GuiChat chat = new net.minecraft.client.gui.GuiChat();
                displayGuiScreen(chat);
                chat.enter(line);
            }
        }
        String click = readFlag("click");  // "x y"
        if (click != null && currentScreen != null) {
            String[] xy = click.trim().split(" ");
            currentScreen.testClick(Integer.parseInt(xy[0]), Integer.parseInt(xy[1]));
        }
        String key = readFlag("key");      // an LWJGL key code, typed on the open screen
        if (key != null && currentScreen != null) currentScreen.testKey((char) 0, Integer.parseInt(key.trim()));
        String hold = readFlag("hold");    // an LWJGL key code held down for a few frames, never passed to keybinds (like Lunar's Right Shift)
        if (hold != null) { org.lwjgl.input.Keyboard.held = Integer.parseInt(hold.trim()); holdFrames = 8; }
        else if (holdFrames > 0 && --holdFrames == 0) org.lwjgl.input.Keyboard.held = -1;
        String bind = readFlag("bind");    // an LWJGL key code, pressed while playing
        if (bind != null && currentScreen == null) {
            KeyBinding.setKeyBindState(Integer.parseInt(bind.trim()), true);
            KeyBinding.setKeyBindState(Integer.parseInt(bind.trim()), false);
        }
    }
    public FontRenderer fontRendererObj = new FontRenderer();
    public EntityRenderer entityRenderer = new EntityRenderer();
    public static int ticks;
    private static int frame;
    private net.minecraft.client.network.NetHandlerPlayClient netHandler;
    public net.minecraft.client.entity.EntityPlayerSP thePlayer;
    private Thread mcThread;

    public boolean isCallingFromMinecraftThread() { return Thread.currentThread() == mcThread; }
    private io.netty.channel.embedded.EmbeddedChannel channel, serverChannel;

    public net.minecraft.client.network.NetHandlerPlayClient getNetHandler() { return netHandler; }

    private static boolean flag(String name) {
        java.io.File f = new java.io.File(System.getProperty("fake.net", "/nonexistent"), name);
        return f.exists() && f.delete();
    }

    private static io.netty.channel.embedded.EmbeddedChannel connect(final net.minecraft.network.NetworkManager nm) {
        return new io.netty.channel.embedded.EmbeddedChannel(new io.netty.channel.ChannelInitializer<io.netty.channel.Channel>() {
            protected void initChannel(io.netty.channel.Channel c) { c.pipeline().addLast("packet_handler", nm); }
        });
    }

    /** Stand-in for the network: connect, traffic and disconnect, driven by flag files from the test. */
    private void network() {
        if (flag("connect")) {
            net.minecraft.network.NetworkManager nm = new net.minecraft.network.NetworkManager(net.minecraft.network.EnumPacketDirection.CLIENTBOUND);
            channel = connect(nm);
            netHandler = new net.minecraft.client.network.NetHandlerPlayClient(nm);
            thePlayer = new net.minecraft.client.entity.EntityPlayerSP(netHandler);
            // singleplayer-style server side in the same game: Prism must leave it alone
            serverChannel = connect(new net.minecraft.network.NetworkManager(net.minecraft.network.EnumPacketDirection.SERVERBOUND));
            nm.setConnectionState(net.minecraft.network.EnumConnectionState.PLAY);   // logged in
            channel.writeInbound(new net.minecraft.network.play.server.S01PacketJoinGame());
            System.out.println("GAME connected");
        }
        if (flag("ping")) {
            // a server list ping: a connection that never reaches PLAY, Prism must not count it
            net.minecraft.network.NetworkManager nm = new net.minecraft.network.NetworkManager(net.minecraft.network.EnumPacketDirection.CLIENTBOUND);
            io.netty.channel.embedded.EmbeddedChannel ping = connect(nm);
            nm.setConnectionState(net.minecraft.network.EnumConnectionState.STATUS);
            ping.writeInbound(new net.minecraft.network.play.server.S02PacketChat("ping"));
            ping.close();
            System.out.println("GAME pinged");
        }
        if (channel == null) return;
        if (flag("traffic")) {
            channel.writeInbound(new net.minecraft.network.play.server.S02PacketChat("hello"));
            channel.writeInbound(new net.minecraft.network.play.server.S02PacketChat("secret"));
            netHandler.getNetworkManager().sendPacket(new net.minecraft.network.play.client.C01PacketChatMessage("/hub"));
            netHandler.getNetworkManager().sendPacket(new net.minecraft.network.play.client.C01PacketChatMessage("/blocked"));
            serverChannel.writeInbound(new net.minecraft.network.play.server.S02PacketChat("server side"));
        }
        java.io.File say = new java.io.File(System.getProperty("fake.net", "/nonexistent"), "say");
        if (say.exists()) {   // the test types these lines into chat
            try {
                java.util.List<String> lines = java.nio.file.Files.readAllLines(say.toPath(), java.nio.charset.StandardCharsets.UTF_8);
                say.delete();
                for (String line : lines) if (!line.isEmpty()) thePlayer.sendChatMessage(line);
            } catch (java.io.IOException e) {
                throw new RuntimeException(e);
            }
        }
        if (flag("chat")) {
            for (String m : new String[] {"hi", "censor me", "/hello big world", "/HookTest:hello \"two words\" x",
                    "/hey alias", "/fail", "/hello", "/prism help", "/server-cmd arg", "/relay"}) {
                thePlayer.sendChatMessage(m);
            }
            // server chat arrives on the network thread, like the real game
            final net.minecraft.network.play.server.S02PacketChat[] in = {
                new net.minecraft.network.play.server.S02PacketChat(new net.minecraft.util.ChatComponentText("§eserver says hi"), (byte) 1),
                new net.minecraft.network.play.server.S02PacketChat(new net.minecraft.util.ChatComponentText("buy spam now"), (byte) 0),
                new net.minecraft.network.play.server.S02PacketChat(new net.minecraft.util.ChatComponentText("replace me"), (byte) 0),
                new net.minecraft.network.play.server.S02PacketChat(new net.minecraft.util.ChatComponentText("§6action"), (byte) 2),
            };
            Thread net = new Thread(() -> { for (net.minecraft.network.play.server.S02PacketChat p : in) netHandler.handleChat(p); }, "Netty Client IO #0");
            net.start();
            try { net.join(); } catch (InterruptedException e) { throw new RuntimeException(e); }
        }
        if (flag("close")) {
            channel.close();
            serverChannel.close();
        }
        channel.runPendingTasks();
        Object out;
        while ((out = channel.readOutbound()) != null) {
            String msg = out instanceof net.minecraft.network.play.client.C01PacketChatMessage
                    ? ((net.minecraft.network.play.client.C01PacketChatMessage) out).getMessage() : "";
            System.out.println("SERVER GOT " + out.getClass().getSimpleName() + " " + msg);
        }
        if (!channel.isActive()) channel = null;
    }
    private final Queue<Runnable> scheduledTasks = new ArrayDeque<>();

    public static Minecraft getMinecraft() { return theMinecraft; }

    public void runTick() { ticks++; }

    /** Like the real game: runs right away when called on the client thread, else queues it. */
    public Object addScheduledTask(Runnable r) {
        if (isCallingFromMinecraftThread()) {
            r.run();
            return null;
        }
        synchronized (scheduledTasks) { scheduledTasks.add(r); }
        return null;
    }

    public static void run() throws Exception {
        Thread.sleep(1500);           // "loading"
        theMinecraft = new Minecraft();
        theMinecraft.mcThread = Thread.currentThread();
        theMinecraft.ingameGUI = new net.minecraftforge.client.GuiIngameForge();
        System.out.println("GAME: started");
        while (true) {                // game loop, 50 fps, a tick every other frame
            synchronized (theMinecraft.scheduledTasks) {
                Runnable r;
                while ((r = theMinecraft.scheduledTasks.poll()) != null) r.run();
            }
            if (frame++ % 2 == 0) theMinecraft.runTick();
            theMinecraft.network();
            theMinecraft.entityRenderer.renderWorldPass(2, 0.5f, System.nanoTime());
            theMinecraft.ingameGUI.renderGameOverlay(0.5f);
            theMinecraft.screenInput();
            if (theMinecraft.currentScreen != null) theMinecraft.currentScreen.drawScreen(200, 120, 0.5f);
            if (new java.io.File(System.getProperty("fake.keys", "/nonexistent")).exists()) {
                new java.io.File(System.getProperty("fake.keys")).delete();
                KeyBinding.setKeyBindState(30, true);    // A
                KeyBinding.setKeyBindState(31, true);    // S
                KeyBinding.setKeyBindState(-100, true);  // left mouse
            }
            Thread.sleep(20);
        }
    }
}
