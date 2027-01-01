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
    private final net.minecraft.client.audio.SoundHandler mcSoundHandler = new net.minecraft.client.audio.SoundHandler();

    public net.minecraft.client.audio.SoundHandler getSoundHandler() { return mcSoundHandler; }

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
        String rclick = readFlag("rclick");  // "x y", right button
        if (rclick != null && currentScreen != null) {
            String[] xy = rclick.trim().split(" ");
            currentScreen.testRightClick(Integer.parseInt(xy[0]), Integer.parseInt(xy[1]));
        }
        String drag = readFlag("drag");  // "x1 y1 x2 y2"
        if (drag != null && currentScreen != null) {
            String[] v = drag.trim().split(" ");
            currentScreen.testDrag(Integer.parseInt(v[0]), Integer.parseInt(v[1]), Integer.parseInt(v[2]), Integer.parseInt(v[3]));
        }
        String mouse = readFlag("mouse");  // "x y": where the mouse is (default 200 120)
        if (mouse != null) {
            String[] xy = mouse.trim().split(" ");
            mouseX = Integer.parseInt(xy[0]);
            mouseY = Integer.parseInt(xy[1]);
        }
        String wheel = readFlag("wheel");  // wheel steps (120 each in LWJGL), e.g. -360 scrolls down
        if (wheel != null && currentScreen != null) {
            org.lwjgl.input.Mouse.wheel = Integer.parseInt(wheel.trim());
            currentScreen.handleMouseInput();
            org.lwjgl.input.Mouse.wheel = 0;
        }
        String chars = readFlag("chars");  // characters typed on the open screen
        if (chars != null && currentScreen != null) for (char ch : chars.trim().toCharArray()) currentScreen.testKey(ch, 0);
        String key = readFlag("key");      // an LWJGL key code, typed on the open screen
        if (key != null && currentScreen != null) currentScreen.testKey((char) 0, Integer.parseInt(key.trim()));
        String hold = readFlag("hold");    // an LWJGL key code held down for a few frames, never passed to keybinds (like Lunar's Right Shift)
        if (hold != null) { org.lwjgl.input.Keyboard.held = Integer.parseInt(hold.trim()); holdFrames = 8; }
        else if (holdFrames > 0 && --holdFrames == 0) org.lwjgl.input.Keyboard.held = -1;
        String bind = readFlag("bind");    // an LWJGL key code, pressed while playing
        if (bind != null && currentScreen == null) {
            KeyBinding.setKeyBindState(Integer.parseInt(bind.trim()), true);
            KeyBinding.onTick(Integer.parseInt(bind.trim()));
            KeyBinding.setKeyBindState(Integer.parseInt(bind.trim()), false);
        }
    }
    public FontRenderer fontRendererObj = new FontRenderer();
    public final net.minecraft.client.gui.GuiPlayerTabOverlay tabList = new net.minecraft.client.gui.GuiPlayerTabOverlay(this);
    private final net.minecraft.client.renderer.texture.TextureManager textures = new net.minecraft.client.renderer.texture.TextureManager();
    public net.minecraft.client.renderer.texture.TextureManager getTextureManager() { return textures; }
    public boolean isIntegratedServerRunning() { return false; }
    public EntityRenderer entityRenderer = new EntityRenderer();
    public static int ticks;
    private static int frame;
    private net.minecraft.client.network.NetHandlerPlayClient netHandler;
    public net.minecraft.client.entity.EntityPlayerSP thePlayer;
    int mouseX = 200, mouseY = 120;
    /** The mouse as LWJGL gives it (window pixels, y from the bottom), at GUI scale 2. */
    public int mouseXRaw() { return mouseX * 2; }
    public int mouseYRaw() { return (240 - mouseY) * 2; }
    private static void displayChat() { theMinecraft.displayGuiScreen(new net.minecraft.client.gui.GuiChat()); }
    final net.minecraft.client.renderer.entity.Render render = new net.minecraft.client.renderer.entity.Render();
    private final net.minecraft.client.renderer.entity.RenderManager renderManager = new net.minecraft.client.renderer.entity.RenderManager(render);
    public net.minecraft.client.settings.GameSettings gameSettings = new net.minecraft.client.settings.GameSettings();
    /** The camera is at your feet (the game interpolates it like every entity). */
    public net.minecraft.client.renderer.entity.RenderManager getRenderManager() {
        renderManager.viewerPosX = thePlayer.posX;
        renderManager.viewerPosY = thePlayer.posY;
        renderManager.viewerPosZ = thePlayer.posZ;
        return renderManager;
    }
    public net.minecraft.entity.Entity getRenderViewEntity() { return thePlayer; }
    /** This frame's name tags: 0 none, 1 the game's labels (vanilla), 2 drawn its own way (Lunar), 3 hidden (vanilla in a Hypixel game). */
    private static int labels;

    /** Whether this frame's labels are printed (a real game draws them every frame; tests look at one). */
    public static boolean watching() { return labels != 0; }

    /** Name tags of the other players, drawn with the world. */
    public static void drawLabels() {
        if (labels == 0 || theMinecraft.theWorld == null) return;
        for (net.minecraft.entity.player.EntityPlayer p : theMinecraft.theWorld.playerEntities) {
            if (p == theMinecraft.thePlayer) continue;
            if (labels == 1) theMinecraft.render.renderName(p, 0, 64, 0);
            else if (labels == 2) theMinecraft.render.renderOwnName(p);
        }
    }
    public net.minecraft.world.World theWorld;
    public net.minecraft.client.multiplayer.PlayerControllerMP playerController;

    /** A Bed Wars-like world: you and two others in teams, a tab list and a sidebar. */
    private void makeWorld() {
        theWorld = new net.minecraft.world.World();
        playerController = new net.minecraft.client.multiplayer.PlayerControllerMP();
        net.minecraft.scoreboard.Scoreboard sb = theWorld.getScoreboard();
        sb.teams.put("Tester", new net.minecraft.scoreboard.ScorePlayerTeam("Red", "§c§lR §c", ""));
        sb.teams.put("Alice", new net.minecraft.scoreboard.ScorePlayerTeam("Red", "§c§lR §c", ""));
        sb.teams.put("Bob", new net.minecraft.scoreboard.ScorePlayerTeam("Blue", "§9§lB §9", " §7[1]"));
        thePlayer.posX = 1.5; thePlayer.posY = 64; thePlayer.posZ = -2.5; thePlayer.health = 18; thePlayer.experienceLevel = 7;
        thePlayer.inventory.currentItem = 2;
        thePlayer.inventory.mainInventory[2] = new net.minecraft.item.ItemStack(new net.minecraft.item.Item("stone_sword"), 1, 0);
        net.minecraft.client.entity.EntityOtherPlayerMP alice = new net.minecraft.client.entity.EntityOtherPlayerMP(
                new com.mojang.authlib.GameProfile(java.util.UUID.fromString("00000000-0000-0000-0000-00000000000a"), "Alice"));
        alice.posX = 4.5; alice.posY = 64; alice.posZ = 1.5; alice.sneaking = true;
        alice.inventory.armorInventory[0] = new net.minecraft.item.ItemStack(new net.minecraft.item.Item("iron_boots"), 1, 0);
        alice.inventory.armorInventory[3] = new net.minecraft.item.ItemStack(new net.minecraft.item.Item("leather_helmet"), 1, 0);
        alice.inventory.mainInventory[0] = new net.minecraft.item.ItemStack(new net.minecraft.item.Item("diamond_sword"), 1, 0)
                .withTag(new net.minecraft.nbt.NBTTagCompound().set("ench", "sharpness")
                        .set("display", new net.minecraft.nbt.NBTTagCompound().set("Name", "§bBlade")
                                .set("Lore", new net.minecraft.nbt.NBTTagList().add("§7Sharp").add("§7Shiny"))));
        net.minecraft.client.entity.EntityOtherPlayerMP bob = new net.minecraft.client.entity.EntityOtherPlayerMP(
                new com.mojang.authlib.GameProfile(java.util.UUID.fromString("00000000-0000-0000-0000-00000000000b"), "Bob"));
        bob.posX = 30; bob.posY = 70; bob.posZ = 0; bob.health = 6;
        theWorld.playerEntities.add(thePlayer);
        theWorld.playerEntities.add(alice);
        theWorld.playerEntities.add(bob);
        // a server's fake player (an NPC): not in the tab list
        net.minecraft.client.entity.EntityOtherPlayerMP npc = new net.minecraft.client.entity.EntityOtherPlayerMP(
                new com.mojang.authlib.GameProfile(java.util.UUID.fromString("00000000-0000-2000-0000-0000000000ff"), "x8f2ka91"));
        npc.posX = 0; npc.posY = 64; npc.posZ = 10;
        theWorld.playerEntities.add(npc);
        // Hypixel's kind: in the tab list for a moment, but a version 2 UUID and a random name
        net.minecraft.client.entity.EntityOtherPlayerMP bot = new net.minecraft.client.entity.EntityOtherPlayerMP(
                new com.mojang.authlib.GameProfile(java.util.UUID.fromString("00000000-0000-2000-8000-0000000000fe"), "5991968j5u"));
        bot.posX = 0; bot.posY = 64; bot.posZ = 12;
        theWorld.playerEntities.add(bot);
        // a real player whose name happens to look random: a normal (version 4) UUID, never an NPC
        net.minecraft.client.entity.EntityOtherPlayerMP randomName = new net.minecraft.client.entity.EntityOtherPlayerMP(
                new com.mojang.authlib.GameProfile(java.util.UUID.fromString("00000000-0000-4000-8000-0000000000fd"), "k3j9x0q2m1"));
        randomName.posX = 0; randomName.posY = 64; randomName.posZ = 15;
        theWorld.playerEntities.add(randomName);
        theWorld.loadedEntityList.addAll(theWorld.playerEntities);
        net.minecraft.entity.item.EntityArmorStand hologram = new net.minecraft.entity.item.EntityArmorStand("§bDiamond Generator");
        hologram.posX = 20; hologram.posY = 66; hologram.posZ = 20;
        theWorld.loadedEntityList.add(hologram);
        net.minecraft.entity.item.EntityItem drop = new net.minecraft.entity.item.EntityItem(
                new net.minecraft.item.ItemStack(new net.minecraft.item.Item("diamond"), 4, 0));
        drop.posX = 20; drop.posY = 64; drop.posZ = 20;
        theWorld.loadedEntityList.add(drop);
        theWorld.blocks.put(new net.minecraft.util.BlockPos(10, 64, 0), new net.minecraft.block.Block("bed").state(2));
        thePlayer.inventory.mainInventory[0] = new net.minecraft.item.ItemStack(new net.minecraft.item.Item("wool"), 48, 14);
        thePlayer.inventory.mainInventory[35] = new net.minecraft.item.ItemStack(new net.minecraft.item.Item("ender_pearl"), 1, 0);
        net.minecraft.world.WorldSettings.GameType s = net.minecraft.world.WorldSettings.GameType.SURVIVAL;
        // in a jumbled order: Prism sorts it like the game (team, then name; spectators last)
        for (Object[] p : new Object[][] {{"Watcher", 9, net.minecraft.world.WorldSettings.GameType.SPECTATOR, null},
                {"Bob", 80, s, null}, {"Tester", 25, s, null}, {"Alice", 40, s, "§6Alice the Great"}, {"5991968j5u", 1, s, null}, {"k3j9x0q2m1", 30, s, null}}) {
            java.util.UUID id = java.util.UUID.nameUUIDFromBytes(((String) p[0]).getBytes());
            for (net.minecraft.entity.player.EntityPlayer e : theWorld.playerEntities)   // the same players as in the world
                if (e.getGameProfile().getName().equals(p[0])) id = e.getUniqueID();
            netHandler.playerInfoMap.put(id, new net.minecraft.client.network.NetworkPlayerInfo(new com.mojang.authlib.GameProfile(id, (String) p[0]),
                    (Integer) p[1], (net.minecraft.world.WorldSettings.GameType) p[2],
                    p[3] == null ? null : new net.minecraft.util.ChatComponentText((String) p[3])));
        }
        sb.sidebar = new net.minecraft.scoreboard.ScoreObjective("§e§lBED WARS");
        sb.scores.put("#hidden", 99);
        sb.scores.put("Tester", 1);   // shown with its team prefix
        sb.scores.put("§fDiamonds", 3);
        sb.scores.put("§7Map: Lighthouse", 5);
        for (net.minecraft.entity.Entity e : theWorld.loadedEntityList) {   // all standing still
            e.lastTickPosX = e.posX;
            e.lastTickPosY = e.posY;
            e.lastTickPosZ = e.posZ;
        }
    }
    private Thread mcThread;

    public boolean isCallingFromMinecraftThread() { return Thread.currentThread() == mcThread; }
    private io.netty.channel.embedded.EmbeddedChannel channel, serverChannel;

    public net.minecraft.client.network.NetHandlerPlayClient getNetHandler() { return netHandler; }

    /** Ticks until the shop opens (flag shop). */
    private static int shopIn;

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
            makeWorld();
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
        java.io.File hear = new java.io.File(System.getProperty("fake.net", "/nonexistent"), "hear");
        if (hear.exists()) {   // the server sends these lines as player chat (on the network thread)
            try {
                java.util.List<String> lines = java.nio.file.Files.readAllLines(hear.toPath(), java.nio.charset.StandardCharsets.UTF_8);
                hear.delete();
                Thread net = new Thread(() -> {
                    for (String line : lines) if (!line.isEmpty())
                        netHandler.handleChat(new net.minecraft.network.play.server.S02PacketChat(new net.minecraft.util.ChatComponentText(line), (byte) 0));
                }, "Netty Client IO #0");
                net.start();
                net.join();
            } catch (java.io.IOException | InterruptedException e) {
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
        String raw = readFlag("packets");   // server packets as wire bytes: "S0BPacketAnimation <hex>" or "wait <ms>" per line
        if (raw != null) {
            try {
                for (String line : raw.split("\n")) {
                    String[] f = line.trim().split(" ");
                    if (f.length < 2) continue;
                    if (f[0].equals("wait")) { Thread.sleep(Long.parseLong(f[1])); continue; }
                    byte[] b = new byte[f[1].length() / 2];
                    for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(f[1].substring(i * 2, i * 2 + 2), 16);
                    channel.writeInbound(Class.forName("net.minecraft.network.play.server." + f[0]).getConstructor(byte[].class).newInstance((Object) b));
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }
        String loc = readFlag("location");   // the Mod API's location event: "server type lobby mode map", "-" for none
        if (loc != null && channel != null) {
            String[] f = loc.trim().split(" ");
            net.minecraft.network.PacketBuffer b = new net.minecraft.network.PacketBuffer(io.netty.buffer.Unpooled.buffer());
            b.writeBoolean(true);
            b.writeVarIntToBuffer(1);
            b.writeString(f[0]);
            for (int i = 1; i < 5; i++) {
                boolean has = i < f.length && !f[i].equals("-");
                b.writeBoolean(has);
                if (has) b.writeString(f[i]);
            }
            channel.writeInbound(new net.minecraft.network.play.server.S3FPacketCustomPayload("hyevent:location", b));
        }
        String book = readFlag("book");   // Hypixel's nick book: a written book in your hand, opened by MC|BOpen; a page per line
        if (book != null && channel != null && thePlayer != null) {
            final net.minecraft.entity.player.InventoryPlayer inv = thePlayer.inventory;
            final int slot = inv.currentItem;
            final net.minecraft.item.ItemStack before = inv.mainInventory[slot];
            net.minecraft.nbt.NBTTagList pages = new net.minecraft.nbt.NBTTagList();
            for (String page : book.split("\n")) if (!page.trim().isEmpty()) pages.add(page.trim());
            inv.mainInventory[slot] = new net.minecraft.item.ItemStack(new net.minecraft.item.Item("written_book"), 1, 0)
                    .withTag(new net.minecraft.nbt.NBTTagCompound().set("pages", pages));
            // like the server: the book, MC|BOpen, then your own item back (S2F), each on the network thread
            Thread net = new Thread(() -> channel.writeInbound(new net.minecraft.network.play.server.S3FPacketCustomPayload("MC|BOpen",
                    new net.minecraft.network.PacketBuffer(io.netty.buffer.Unpooled.buffer()))), "Netty Client IO #0");
            net.start();
            try { net.join(); } catch (InterruptedException e) { throw new RuntimeException(e); }
            synchronized (scheduledTasks) { scheduledTasks.add(() -> inv.mainInventory[slot] = before); }
        }
        String title = readFlag("title");   // a title in the middle of the screen
        if (title != null && channel != null) channel.writeInbound(new net.minecraft.network.play.server.S45PacketTitle(
                net.minecraft.network.play.server.S45PacketTitle.Type.TITLE, new net.minecraft.util.ChatComponentText(title.trim())));
        String sys = readFlag("system");   // server messages (type 1), one per line (a written \\n starts a new line in one message), on the network thread
        if (sys != null) {
            Thread net = new Thread(() -> {
                for (String line : sys.split("\n")) if (!line.isEmpty())
                    netHandler.handleChat(new net.minecraft.network.play.server.S02PacketChat(new net.minecraft.util.ChatComponentText(line.replace("\\n", "\n")), (byte) 1));
            }, "Netty Client IO #0");
            net.start();
            try { net.join(); } catch (InterruptedException e) { throw new RuntimeException(e); }
        }
        String hy = readFlag("hypixel");   // "1": a Hypixel-like server (/l bedwars, a Bed Wars lobby with the Doubles NPC, its menus); "0": quiet
        if (hy != null) {
            hypixelLobby = hy.trim().equals("1");
            System.out.println("GAME hypixel lobby " + hypixelLobby);
        }
        synchronized (serverQueue) {   // the server's answers to what the player did last frame
            net.minecraft.network.Packet p;
            while ((p = serverQueue.poll()) != null) channel.writeInbound(p);
        }
        if (flag("openmenu")) {   // the server opens Hypixel's "Play Bed Wars" menu and fills it
            net.minecraft.item.ItemStack[] all = new net.minecraft.item.ItemStack[27 + 36];
            all[11] = new net.minecraft.item.ItemStack(new net.minecraft.item.Item("sign"), 1, 0)
                    .withTag(new net.minecraft.nbt.NBTTagCompound().set("display", new net.minecraft.nbt.NBTTagCompound().set("Name", "§aMap Selector (Doubles)")));
            all[27] = new net.minecraft.item.ItemStack(new net.minecraft.item.Item("wool"), 48, 14);   // your inventory below
            channel.writeInbound(new net.minecraft.network.play.server.S2DPacketOpenWindow(5, "minecraft:container",
                    new net.minecraft.util.ChatComponentText("§8Play Bed Wars"), 27));
            channel.writeInbound(new net.minecraft.network.play.server.S30PacketWindowItems(5, all));
            channel.writeInbound(new net.minecraft.network.play.server.S2FPacketSetSlot(5, 15, new net.minecraft.item.ItemStack(
                    new net.minecraft.item.Item("fireworks"), 1, 0)));
        }
        if (flag("close")) {
            theWorld = null;
            channel.close();
            serverChannel.close();
        }
        channel.runPendingTasks();
        Object out;
        while ((out = channel.readOutbound()) != null) {
            String msg = out instanceof net.minecraft.network.play.client.C01PacketChatMessage
                    ? ((net.minecraft.network.play.client.C01PacketChatMessage) out).getMessage() : described(out);
            System.out.println("SERVER GOT " + out.getClass().getSimpleName() + " " + msg);
            if (out instanceof net.minecraft.network.play.client.C01PacketChatMessage && hypixelLobby
                    && ((net.minecraft.network.play.client.C01PacketChatMessage) out).getMessage().equals("/l bedwars"))
                joinBedWarsLobby();
            if (out instanceof net.minecraft.network.play.client.C0EPacketClickWindow && hypixelLobby)
                lobbyClick((net.minecraft.network.play.client.C0EPacketClickWindow) out);
            if (out instanceof net.minecraft.network.play.client.C0EPacketClickWindow) {
                // the lobby menu's "Map Selector": the server refuses the click (the item stays) and closes the menu
                net.minecraft.network.play.client.C0EPacketClickWindow c = (net.minecraft.network.play.client.C0EPacketClickWindow) out;
                if (c.windowId == 5 && c.slot == 11) {
                    channel.writeInbound(new net.minecraft.network.play.server.S32PacketConfirmTransaction(c.windowId, c.action, false));
                    channel.writeInbound(new net.minecraft.network.play.server.S2EPacketCloseWindow(c.windowId));
                }
            }
        }
        if (!channel.isActive()) channel = null;
    }
    private final Queue<Runnable> scheduledTasks = new ArrayDeque<>();

    public static Minecraft getMinecraft() { return theMinecraft; }

    private float sentYaw, sentPitch;
    private boolean hypixelLobby;
    private int mapPage;
    /** Packets the server sends next frame. */
    public static final java.util.Queue<net.minecraft.network.Packet> serverQueue = new java.util.ArrayDeque<>();

    private static net.minecraft.item.ItemStack named(String id, String name) {
        return new net.minecraft.item.ItemStack(new net.minecraft.item.Item(id), 1, 0)
                .withTag(new net.minecraft.nbt.NBTTagCompound().set("display", new net.minecraft.nbt.NBTTagCompound().set("Name", name)));
    }

    private static void serverSends(net.minecraft.network.Packet p) { synchronized (serverQueue) { serverQueue.add(p); } }

    private static net.minecraft.network.play.server.S3FPacketCustomPayload location(String server, String type, String lobby, String mode, String map) {
        net.minecraft.network.PacketBuffer b = new net.minecraft.network.PacketBuffer(io.netty.buffer.Unpooled.buffer());
        b.writeBoolean(true);
        b.writeVarIntToBuffer(1);
        b.writeString(server);
        for (String v : new String[] {type, lobby, mode, map}) {
            b.writeBoolean(v != null);
            if (v != null) b.writeString(v);
        }
        return new net.minecraft.network.play.server.S3FPacketCustomPayload("hyevent:location", b);
    }

    /** /l bedwars: a new world, Hypixel says where you are, the Doubles NPC under its hologram and the Teleport Stick in slot 7. */
    private void joinBedWarsLobby() {
        serverSends(new net.minecraft.network.play.server.S01PacketJoinGame());
        serverSends(location("lobby7", "BEDWARS", "bedwarslobby7", "LOBBY", null));
        thePlayer.posX = 1.5; thePlayer.posZ = -2.5;
        thePlayer.inventory.mainInventory[7] = named("blaze_rod", "§aTeleport Stick §7(Right Click)");
        net.minecraft.entity.item.EntityArmorStand h = new net.minecraft.entity.item.EntityArmorStand("§bDoubles§7 [v1.11.3]");
        h.posX = 0; h.posY = 66.2; h.posZ = 10;
        theWorld.loadedEntityList.add(h);
        System.out.println("GAME joined the bed wars lobby");
    }

    /**
     * The Teleport Stick: up to 10 blocks the way you look, stopping just short of where the look meets
     * the lobby floor's top (y 64), as the real one stops at blocks.
     */
    public static void teleportStick() {
        net.minecraft.client.entity.EntityPlayerSP p = theMinecraft.thePlayer;
        double yaw = Math.toRadians(p.rotationYaw), pitch = Math.toRadians(p.rotationPitch);
        double far = 10;
        if (pitch > 0.001) far = Math.min(far, Math.max(0, (p.posY + 1.62 - 64) / Math.tan(pitch) - 0.7));
        p.posX += -Math.sin(yaw) * far;
        p.posZ += Math.cos(yaw) * far;
        System.out.println(String.format(java.util.Locale.ROOT, "GAME teleported to %.1f %.1f", p.posX, p.posZ));
    }

    /** The Doubles NPC clicked: its "Play Bed Wars" menu. */
    public static void npcClicked(net.minecraft.entity.Entity npc) {
        if (!theMinecraft.hypixelLobby || !(npc instanceof net.minecraft.entity.player.EntityPlayer)
                || !((net.minecraft.entity.player.EntityPlayer) npc).getGameProfile().getName().equals("x8f2ka91")) return;
        // the game's own reach: 3 blocks from the eyes to the NPC's box
        net.minecraft.client.entity.EntityPlayerSP me = theMinecraft.thePlayer;
        double ey = me.posY + 1.62;
        double cx = Math.max(npc.posX - 0.3, Math.min(me.posX, npc.posX + 0.3)), cz = Math.max(npc.posZ - 0.3, Math.min(me.posZ, npc.posZ + 0.3));
        double cy = Math.max(npc.posY, Math.min(ey, npc.posY + 1.8));
        double d = Math.sqrt(Math.pow(cx - me.posX, 2) + Math.pow(cy - ey, 2) + Math.pow(cz - me.posZ, 2));
        if (d > 3.0) { System.out.println("GAME npc too far " + d); return; }
        net.minecraft.item.ItemStack[] all = new net.minecraft.item.ItemStack[27 + 36];
        all[11] = named("bed", "§aBed Wars (Doubles)");
        all[15] = named("sign", "§aMap Selector (Doubles)");
        serverSends(new net.minecraft.network.play.server.S2DPacketOpenWindow(7, "minecraft:container", new net.minecraft.util.ChatComponentText("Play Bed Wars"), 27));
        serverSends(new net.minecraft.network.play.server.S30PacketWindowItems(7, all));
    }

    private void lobbyClick(net.minecraft.network.play.client.C0EPacketClickWindow c) {
        if (c.windowId == 7 && c.slot == 15) {   // Map Selector: page 1 of the maps, in a new menu
            mapPage = 1;
            serverSends(new net.minecraft.network.play.server.S2DPacketOpenWindow(8, "minecraft:container", new net.minecraft.util.ChatComponentText("Bed Wars Doubles"), 36));
            sendMapPage();
        } else if (c.windowId == 8 && c.slot == 35 && mapPage == 1) {   // Next Page: the same menu filled again
            mapPage = 2;
            sendMapPage();
        } else if (c.windowId == 8 && c.item != null) {   // a map: off to the game
            String name = c.item.getDisplayName().replaceAll("\u00a7.", "");
            serverSends(new net.minecraft.network.play.server.S2EPacketCloseWindow(8));
            serverSends(new net.minecraft.network.play.server.S01PacketJoinGame());
            serverSends(location("mini9", "BEDWARS", null, "BEDWARS_EIGHT_TWO", name.equals("Random Map") ? "Glacier" : name.equals("Random Favorite") ? "Aquarium" : name));
            System.out.println("GAME sent to " + name);
        }
    }

    private void sendMapPage() {
        net.minecraft.item.ItemStack[] all = new net.minecraft.item.ItemStack[36 + 36];
        if (mapPage == 1) {
            all[10] = named("paper", "§aAquarium");
            all[11] = named("paper", "§aGlacier");
            all[35] = named("arrow", "§aNext Page");
        } else {
            all[10] = named("paper", "§aLighthouse");
            all[11] = named("paper", "§aLight Tower");
            all[27] = named("arrow", "§aPrevious Page");
        }
        all[30] = named("diamond", "§bRandom Favorite");
        all[31] = named("fireworks", "§aRandom Map");
        serverSends(new net.minecraft.network.play.server.S30PacketWindowItems(8, all));
    }

    /** A packet's own description, if it has one. */
    private static String described(Object packet) {
        try {
            return packet.getClass().getMethod("toString").getDeclaringClass() == Object.class ? "" : packet.toString();
        } catch (NoSuchMethodException e) {
            return "";
        }
    }

    public void runTick() {
        ticks++;
        // like onUpdateWalkingPlayer: the server hears where you look once a tick, when it changed
        if (thePlayer != null && netHandler != null && channel != null
                && (thePlayer.rotationYaw != sentYaw || thePlayer.rotationPitch != sentPitch)) {
            sentYaw = thePlayer.rotationYaw;
            sentPitch = thePlayer.rotationPitch;
            netHandler.getNetworkManager().sendPacket(new net.minecraft.network.play.client.C05PacketPlayerLook(sentYaw, sentPitch));
        }
        if (ingameGUI != null) ingameGUI.updateTick();
        if (thePlayer != null) for (net.minecraft.potion.PotionEffect e : thePlayer.effects.values())   // effects run out
            if (--e.duration <= 0) thePlayer.effects.remove(e.getPotionID());
    }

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
            // name tags of the other players for one frame: the game's way, or the client's own
            labels = theMinecraft.theWorld == null ? 0 : flag("labels") ? 1 : flag("ownlabels") ? 2 : flag("hiddenlabels") ? 3 : 0;
            if (labels != 0) System.out.println("GAME LABELS start");
            theMinecraft.entityRenderer.renderWorldPass(2, 0.5f, System.nanoTime());
            if (labels != 0) System.out.println("GAME LABELS end");
            labels = 0;
            theMinecraft.ingameGUI.renderGameOverlay(0.5f);
            String eff = readFlag("effect");   // a potion effect on you: "id ticks amplifier"
            if (eff != null && theMinecraft.thePlayer != null) {
                String[] f = eff.trim().split(" ");
                theMinecraft.thePlayer.effects.put(Integer.parseInt(f[0]), new net.minecraft.potion.PotionEffect(Integer.parseInt(f[0]),
                        Integer.parseInt(f[1]), Integer.parseInt(f[2])));
            }
            String stand = readFlag("stand");   // hologram lines: "x y z text" per line (an invisible armour stand each)
            if (stand != null && theMinecraft.theWorld != null) {
                for (String line : stand.split("\n")) {
                    String[] f = line.trim().split(" ", 4);
                    if (f.length < 4) continue;
                    net.minecraft.entity.item.EntityArmorStand h = new net.minecraft.entity.item.EntityArmorStand(f[3]);
                    h.posX = Double.parseDouble(f[0]); h.posY = Double.parseDouble(f[1]); h.posZ = Double.parseDouble(f[2]);
                    theMinecraft.theWorld.loadedEntityList.add(h);
                }
            }
            if (flag("shop") && theMinecraft.thePlayer != null) {
                // 4 iron and 6 emeralds, a tick before the shop opens: its sword's "don't have enough" is out of date
                theMinecraft.thePlayer.inventory.mainInventory[20] = new net.minecraft.item.ItemStack(new net.minecraft.item.Item("iron_ingot"), 4, 0);
                theMinecraft.thePlayer.inventory.mainInventory[21] = new net.minecraft.item.ItemStack(new net.minecraft.item.Item("emerald"), 6, 0);
                shopIn = 3;
            }
            if (shopIn > 0 && --shopIn == 0 && theMinecraft.thePlayer != null) {   // Bed Wars' Item Shop: a chest menu with priced items
                final net.minecraft.entity.player.InventoryPlayer pi = theMinecraft.thePlayer.inventory;
                net.minecraft.inventory.IInventory mine = new net.minecraft.inventory.IInventory() {
                    public net.minecraft.item.ItemStack getStackInSlot(int i) { return pi.mainInventory[i]; }
                    public net.minecraft.util.IChatComponent getDisplayName() { return new net.minecraft.util.ChatComponentText("Inventory"); }
                };
                net.minecraft.inventory.InventoryBasic shop = new net.minecraft.inventory.InventoryBasic("Item Shop", 27);
                String[][] items = {{"wool", "§7Cost: §f4 Iron", "§eClick to purchase!"}, {"diamond_sword", "§7Cost: §26 Emeralds", "§cYou don't have enough Emeralds!"},
                        {"iron_boots", "§aUNLOCKED"}, {"golden_apple", "§7Cost: §63 Gold"}, {"stone_sword", "§7Cost: §f10 Iron"}};
                for (int i = 0; i < items.length; i++) {
                    net.minecraft.nbt.NBTTagList lore = new net.minecraft.nbt.NBTTagList();
                    for (int j = 1; j < items[i].length; j++) lore.add(items[i][j]);
                    shop.items[10 + i] = new net.minecraft.item.ItemStack(new net.minecraft.item.Item(items[i][0]), 1, 0)
                            .withTag(new net.minecraft.nbt.NBTTagCompound().set("display", new net.minecraft.nbt.NBTTagCompound().set("Lore", lore)));
                }
                theMinecraft.displayGuiScreen(new net.minecraft.client.gui.inventory.GuiChest(mine, shop, 3));
            }
            String click = readFlag("menuclick");   // a left click on a menu slot
            if (click != null && theMinecraft.currentScreen instanceof net.minecraft.client.gui.inventory.GuiContainer)
                ((net.minecraft.client.gui.inventory.GuiContainer) theMinecraft.currentScreen).testSlotClick(Integer.parseInt(click.trim()), 0, 0);
            String mode = readFlag("gamemode");   // a tab entry's game mode: "name SPECTATOR|SURVIVAL"
            if (mode != null && theMinecraft.netHandler != null) {
                String[] f = mode.trim().split(" ");
                for (net.minecraft.client.network.NetworkPlayerInfo i : theMinecraft.netHandler.playerInfoMap.values())
                    if (i.getGameProfile().getName().equals(f[0])) i.type = net.minecraft.world.WorldSettings.GameType.valueOf(f[1]);
            }
            String head = readFlag("tabheader");   // the server's tab list header (\n between lines)
            if (head != null && theMinecraft != null) theMinecraft.tabList.setHeader(new net.minecraft.util.ChatComponentText(head.replaceAll("\\n$", "")));
            String foot = readFlag("tabfooter");   // the server's tab list footer (\n between lines)
            if (foot != null && theMinecraft != null) theMinecraft.tabList.setFooter(new net.minecraft.util.ChatComponentText(foot.replaceAll("\\n$", "")));
            String add = readFlag("tabadd");   // players joining: "uuid name textures" per line ("-" for no skin), in the world too
            if (add != null && theMinecraft.theWorld != null) {
                for (String line : add.split("\n")) {
                    String[] f = line.trim().split(" ");
                    if (f.length < 3) continue;
                    java.util.UUID id = java.util.UUID.fromString(f[0]);
                    com.mojang.authlib.GameProfile gp = new com.mojang.authlib.GameProfile(id, f[1]);
                    if (!f[2].equals("-")) gp.getProperties().put("textures", new com.mojang.authlib.properties.Property("textures", f[2]));
                    theMinecraft.netHandler.playerInfoMap.put(id, new net.minecraft.client.network.NetworkPlayerInfo(gp, 50,
                            net.minecraft.world.WorldSettings.GameType.SURVIVAL, null));
                    net.minecraft.client.entity.EntityOtherPlayerMP e = new net.minecraft.client.entity.EntityOtherPlayerMP(gp);
                    e.posX = e.lastTickPosX = 3; e.posY = e.lastTickPosY = 64; e.posZ = e.lastTickPosZ = 4;
                    theMinecraft.theWorld.playerEntities.add(e);
                    theMinecraft.theWorld.loadedEntityList.add(e);
                }
            }
            String teams = readFlag("team");   // scoreboard teams: "name team prefix" per line
            if (teams != null && theMinecraft.theWorld != null) {
                for (String line : teams.split("\n")) {
                    String[] f = line.trim().split(" ", 3);
                    if (f.length < 3) continue;
                    if (f[1].equals("-")) theMinecraft.theWorld.getScoreboard().teams.remove(f[0]);   // "name - -": off their team
                    else theMinecraft.theWorld.getScoreboard().teams.put(f[0], new net.minecraft.scoreboard.ScorePlayerTeam(f[1], f[2], ""));
                }
            }
            String gone = readFlag("tabremove");   // players leaving: a uuid per line
            if (gone != null && theMinecraft.theWorld != null) {
                for (String line : gone.split("\n")) {
                    if (line.trim().isEmpty()) continue;
                    java.util.UUID id = java.util.UUID.fromString(line.trim());
                    theMinecraft.netHandler.playerInfoMap.remove(id);
                    theMinecraft.theWorld.playerEntities.removeIf(e -> e instanceof net.minecraft.entity.player.EntityPlayer
                            && id.equals(((net.minecraft.entity.player.EntityPlayer) e).getGameProfile().getId()));
                    theMinecraft.theWorld.loadedEntityList.removeIf(e -> e instanceof net.minecraft.entity.player.EntityPlayer
                            && id.equals(((net.minecraft.entity.player.EntityPlayer) e).getGameProfile().getId()));
                }
            }
            if (flag("openchat")) displayChat();   // the chat key: an empty chat box
            String chatlog = readFlag("chatlog");   // "1" prints the chat box's lines, faces and hovers as drawn, "0" stops
            if (chatlog != null) net.minecraft.client.gui.GuiNewChat.log = chatlog.trim().equals("1");
            String hotbarlog = readFlag("hotbarlog");   // "1" prints where the hotbar's selection box lands, "0" stops
            if (hotbarlog != null) net.minecraft.client.gui.Gui.logHotbar = hotbarlog.trim().equals("1");
            String slot = readFlag("slot");   // the held hotbar slot (0-8)
            if (slot != null && theMinecraft.thePlayer != null) theMinecraft.thePlayer.inventory.currentItem = Integer.parseInt(slot.trim());
            if (flag("hitboxes") && theMinecraft.theWorld != null)   // F3+B for one frame: each other player's hitbox
                for (Object e : theMinecraft.theWorld.playerEntities)
                    if (e != theMinecraft.thePlayer) theMinecraft.renderManager.testHitbox((net.minecraft.entity.Entity) e);
            String side = readFlag("sidebar");   // a line added to the sidebar (its score is 2)
            if (side != null && theMinecraft.theWorld != null) theMinecraft.theWorld.getScoreboard().scores.put(side.trim(), 2);
            String barTitle = readFlag("sidebartitle");   // the sidebar's title
            if (barTitle != null && theMinecraft.theWorld != null)
                theMinecraft.theWorld.getScoreboard().sidebar = new net.minecraft.scoreboard.ScoreObjective(barTitle.trim());
            String unside = readFlag("sidebarremove");   // a sidebar line taken away
            if (unside != null && theMinecraft.theWorld != null) theMinecraft.theWorld.getScoreboard().scores.remove(unside.trim());
            String health = readFlag("tabhealth");   // the tab list's values: "name value" per line; empty takes it away
            if (health != null && theMinecraft.theWorld != null) {
                net.minecraft.scoreboard.Scoreboard sb = theMinecraft.theWorld.getScoreboard();
                sb.tabScores.clear();
                for (String line : health.split("\n")) {
                    String[] f = line.trim().split(" ");
                    if (f.length == 2) sb.tabScores.put(f[0], Integer.parseInt(f[1]));
                }
                sb.tab = sb.tabScores.isEmpty() ? null : new net.minecraft.scoreboard.ScoreObjective("health");
            }
            String under = readFlag("belowname");   // the values under players' names: "name value" per line; empty takes them away
            if (under != null && theMinecraft.theWorld != null) {
                net.minecraft.scoreboard.Scoreboard sb = theMinecraft.theWorld.getScoreboard();
                sb.belowScores.clear();
                for (String l : under.split("\n")) {
                    String[] f = l.trim().split(" ");
                    if (f.length == 2) sb.belowScores.put(f[0], Integer.parseInt(f[1]));
                }
                sb.below = sb.belowScores.isEmpty() ? null : new net.minecraft.scoreboard.ScoreObjective("\u00a74\u2764");
            }
            if (flag("tab") && theMinecraft.theWorld != null) {   // the tab key held for one frame
                net.minecraft.client.gui.FontRenderer.logAll = true;
                System.out.println("GAME TAB start");
                theMinecraft.tabList.renderPlayerlist(427, theMinecraft.theWorld.getScoreboard(), theMinecraft.theWorld.getScoreboard().tab);
                System.out.println("GAME TAB end");
                net.minecraft.client.gui.FontRenderer.logAll = false;
            }
            theMinecraft.screenInput();
            if (theMinecraft.currentScreen != null) theMinecraft.currentScreen.drawScreen(theMinecraft.mouseX, theMinecraft.mouseY, 0.5f);
            if (new java.io.File(System.getProperty("fake.keys", "/nonexistent")).exists()) {
                new java.io.File(System.getProperty("fake.keys")).delete();
                // like Minecraft.runTick: the held state, then a press for isPressed()
                KeyBinding.setKeyBindState(30, true);    // A
                KeyBinding.onTick(30);
                KeyBinding.setKeyBindState(31, true);    // S
                KeyBinding.onTick(31);
                KeyBinding.setKeyBindState(-100, true);  // left mouse
                KeyBinding.onTick(-100);
            }
            Thread.sleep(20);
        }
    }
}
