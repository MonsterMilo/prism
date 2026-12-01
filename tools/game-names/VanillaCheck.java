import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Runs Prism's game data reader on the real vanilla Minecraft 1.8.9 classes (no game window): builds a
 * world with players, teams, a tab list, a sidebar and items out of the game's own objects, then prints
 * what Prism reads. Checks every vanilla name and descriptor in Names.java for real.
 *
 *     java -cp prism-core.jar tools/game-names/VanillaCheck.java <client.jar> <libraries folder> \
 *         <mcp_stable dir> <mcp srg dir>
 *
 * The libraries are the 1.8.9 ones from the launcher (authlib, guava, netty, log4j, lwjgl...).
 */
@SuppressWarnings("deprecation")
public class VanillaCheck {
    static ClassLoader game;
    static final Map<String, String> notchClass = new HashMap<>();
    static final Map<String, List<String[]>> methods = new HashMap<>(), fields = new HashMap<>();
    static sun.misc.Unsafe unsafe;

    public static void main(String[] a) throws Exception {
        List<URL> urls = new ArrayList<>();
        urls.add(new File(a[0]).toURI().toURL());
        for (File f : new File(a[1]).listFiles()) urls.add(f.toURI().toURL());
        game = new URLClassLoader(urls.toArray(new URL[0]), VanillaCheck.class.getClassLoader());
        loadMappings(a[2], a[3]);
        Field uf = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        unsafe = (sun.misc.Unsafe) uf.get(null);

        call(null, "net/minecraft/init/Bootstrap", "register");

        // the game, a world, a scoreboard
        Object mc = alloc("net/minecraft/client/Minecraft");
        setStatic("net/minecraft/client/Minecraft", "theMinecraft", mc);
        Object world = alloc("net/minecraft/client/multiplayer/WorldClient");
        set(world, "net/minecraft/world/World", "playerEntities", new ArrayList<>());
        set(world, "net/minecraft/world/World", "loadedEntityList", new ArrayList<>());
        set(world, "net/minecraft/world/World", "rand", new java.util.Random());
        set(world, "net/minecraft/world/World", "provider", alloc("net/minecraft/world/WorldProviderSurface"));
        Object info = alloc("net/minecraft/world/storage/WorldInfo");
        set(info, "net/minecraft/world/storage/WorldInfo", "worldTime", 6000L);
        set(world, "net/minecraft/world/World", "worldInfo", info);
        set(world, "net/minecraft/world/World", "worldBorder", cls("net/minecraft/world/border/WorldBorder").getConstructor().newInstance());
        Object sb = cls("net/minecraft/scoreboard/Scoreboard").getConstructor().newInstance();
        set(world, "net/minecraft/world/World", "worldScoreboard", sb);
        set(mc, "net/minecraft/client/Minecraft", "theWorld", world);

        Object red = call(sb, "net/minecraft/scoreboard/Scoreboard", "createTeam", "Red");
        call(red, "net/minecraft/scoreboard/ScorePlayerTeam", "setNamePrefix", "§c§lR §c");
        Object blue = call(sb, "net/minecraft/scoreboard/Scoreboard", "createTeam", "Blue");
        call(blue, "net/minecraft/scoreboard/ScorePlayerTeam", "setNamePrefix", "§9§lB §9");
        call(blue, "net/minecraft/scoreboard/ScorePlayerTeam", "setNameSuffix", " §7[1]");
        for (String[] p : new String[][] {{"Tester", "Red"}, {"Alice", "Red"}, {"Bob", "Blue"}})
            call(sb, "net/minecraft/scoreboard/Scoreboard", "addPlayerToTeam", p[0], p[1]);
        Object dummy = getStatic("net/minecraft/scoreboard/IScoreObjectiveCriteria", "DUMMY");
        Object obj = call(sb, "net/minecraft/scoreboard/Scoreboard", "addScoreObjective", "sidebar", dummy);
        call(obj, "net/minecraft/scoreboard/ScoreObjective", "setDisplayName", "§e§lBED WARS");
        call(sb, "net/minecraft/scoreboard/Scoreboard", "setObjectiveInDisplaySlot", 1, obj);
        for (Object[] s : new Object[][] {{"#hidden", 99}, {"Tester", 1}, {"§fDiamonds", 3}, {"§7Map: Lighthouse", 5}}) {
            Object score = call(sb, "net/minecraft/scoreboard/Scoreboard", "getValueFromObjective", s[0], obj);
            call(score, "net/minecraft/scoreboard/Score", "setScorePoints", s[1]);
        }

        // players: two others, and you (an EntityPlayerSP with the same state as a constructed player)
        Object alice = player(world, "Alice", 4.5, 64, 1.5);
        call(alice, "net/minecraft/entity/Entity", "setSneaking", true);
        Object aliceInv = get(alice, "net/minecraft/entity/player/EntityPlayer", "inventory");
        Object armor = get(aliceInv, "net/minecraft/entity/player/InventoryPlayer", "armorInventory");
        Array.set(armor, 0, stack("iron_boots"));
        Array.set(armor, 3, stack("leather_helmet"));
        Object sword = stack("diamond_sword");
        call(sword, "net/minecraft/item/ItemStack", "setStackDisplayName", "§bBlade");
        Object tag = call(sword, "net/minecraft/item/ItemStack", "getTagCompound");
        Object display = call(tag, "net/minecraft/nbt/NBTTagCompound", "getCompoundTag", "display");
        Object lore = cls("net/minecraft/nbt/NBTTagList").getConstructor().newInstance();
        for (String line : new String[] {"§7Sharp", "§7Shiny"})
            call(lore, "net/minecraft/nbt/NBTTagList", "appendTag", cls("net/minecraft/nbt/NBTTagString").getConstructor(String.class).newInstance(line));
        call(display, "net/minecraft/nbt/NBTTagCompound", "setTag", "Lore", lore);
        Object ench = cls("net/minecraft/nbt/NBTTagList").getConstructor().newInstance();
        call(ench, "net/minecraft/nbt/NBTTagList", "appendTag", cls("net/minecraft/nbt/NBTTagCompound").getConstructor().newInstance());
        call(tag, "net/minecraft/nbt/NBTTagCompound", "setTag", "ench", ench);
        Array.set(get(aliceInv, "net/minecraft/entity/player/InventoryPlayer", "mainInventory"), 0, sword);
        Object bob = player(world, "Bob", 30, 70, 0);
        player(world, "x8f2ka91", 0, 64, 10);   // a server NPC: not in the tab list
        Object stand = cls("net/minecraft/entity/item/EntityArmorStand").getConstructor(cls("net/minecraft/world/World")).newInstance(world);
        call(stand, "net/minecraft/entity/Entity", "setCustomNameTag", "§bDiamond Generator");
        call(stand, "net/minecraft/entity/Entity", "setInvisible", true);
        Object drop = cls("net/minecraft/entity/item/EntityItem").getConstructor(cls("net/minecraft/world/World"),
                double.class, double.class, double.class, cls("net/minecraft/item/ItemStack")).newInstance(world, 20.0, 64.0, 20.0, stack("diamond"));
        call(call(drop, "net/minecraft/entity/item/EntityItem", "getEntityItem"), "net/minecraft/item/ItemStack", "setItemDamage", 0);
        set(call(drop, "net/minecraft/entity/item/EntityItem", "getEntityItem"), "net/minecraft/item/ItemStack", "stackSize", 4);
        @SuppressWarnings("unchecked") List<Object> loaded = (List<Object>) get(world, "net/minecraft/world/World", "loadedEntityList");
        loaded.add(stand);
        loaded.add(drop);

        // a bed at 10,64,0 in a loaded chunk
        Object chunks = cls("net/minecraft/client/multiplayer/ChunkProviderClient").getConstructor(cls("net/minecraft/world/World")).newInstance(world);
        set(world, "net/minecraft/world/World", "chunkProvider", chunks);
        Object chunk = call(chunks, "net/minecraft/client/multiplayer/ChunkProviderClient", "loadChunk", 0, 0);
        Object storage = cls("net/minecraft/world/chunk/storage/ExtendedBlockStorage").getConstructor(int.class, boolean.class).newInstance(64, true);
        Array.set(get(chunk, "net/minecraft/world/chunk/Chunk", "storageArrays"), 4, storage);
        Object bed = call(null, "net/minecraft/block/Block", "getBlockFromName", "bed");
        call(storage, "net/minecraft/world/chunk/storage/ExtendedBlockStorage", "set", 10, 0, 0,
                call(bed, "net/minecraft/block/Block", "getStateFromMeta", 2));
        call(bob, "net/minecraft/entity/EntityLivingBase", "setHealth", 6f);

        Object template = player(world, "Tester", 1.5, 64, -2.5);
        Object me = alloc("net/minecraft/client/entity/EntityPlayerSP");
        for (Class<?> c = template.getClass().getSuperclass(); c != Object.class; c = c.getSuperclass())
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                copyField(f, template, me);
            }
        @SuppressWarnings("unchecked") List<Object> players = (List<Object>) get(world, "net/minecraft/world/World", "playerEntities");
        players.remove(template);
        players.add(0, me);
        loaded.addAll(players);
        call(me, "net/minecraft/entity/EntityLivingBase", "setHealth", 18f);
        set(me, "net/minecraft/entity/player/EntityPlayer", "experienceLevel", 7);
        Object myInv = get(me, "net/minecraft/entity/player/EntityPlayer", "inventory");
        set(myInv, "net/minecraft/entity/player/InventoryPlayer", "player", me);
        set(myInv, "net/minecraft/entity/player/InventoryPlayer", "currentItem", 2);
        Array.set(get(myInv, "net/minecraft/entity/player/InventoryPlayer", "mainInventory"), 2, stack("stone_sword"));
        Array.set(get(myInv, "net/minecraft/entity/player/InventoryPlayer", "mainInventory"), 35, stack("ender_pearl"));
        set(mc, "net/minecraft/client/Minecraft", "thePlayer", me);
        Object controller = alloc("net/minecraft/client/multiplayer/PlayerControllerMP");
        Object survival = getStatic("net/minecraft/world/WorldSettings$GameType", "SURVIVAL");
        set(controller, "net/minecraft/client/multiplayer/PlayerControllerMP", "currentGameType", survival);
        set(mc, "net/minecraft/client/Minecraft", "playerController", controller);

        // the tab list
        Object net = alloc("net/minecraft/client/network/NetHandlerPlayClient");
        Map<UUID, Object> infos = new java.util.LinkedHashMap<>();
        set(net, "net/minecraft/client/network/NetHandlerPlayClient", "playerInfoMap", infos);
        set(me, "net/minecraft/client/entity/EntityPlayerSP", "sendQueue", net);
        Class<?> profileClass = game.loadClass("com.mojang.authlib.GameProfile");
        for (Object[] p : new Object[][] {{"Watcher", 9, "SPECTATOR", null}, {"Bob", 80, "SURVIVAL", null},
                {"Tester", 25, "SURVIVAL", null}, {"Alice", 40, "SURVIVAL", "§6Alice the Great"}}) {
            UUID id = UUID.nameUUIDFromBytes(((String) p[0]).getBytes());
            Object profile = profileClass.getConstructor(UUID.class, String.class).newInstance(id, p[0]);
            Object i = cls("net/minecraft/client/network/NetworkPlayerInfo").getConstructor(profileClass).newInstance(profile);
            set(i, "net/minecraft/client/network/NetworkPlayerInfo", "responseTime", p[1]);
            set(i, "net/minecraft/client/network/NetworkPlayerInfo", "gameType", getStatic("net/minecraft/world/WorldSettings$GameType", (String) p[2]));
            if (p[3] != null) set(i, "net/minecraft/client/network/NetworkPlayerInfo", "displayName",
                    cls("net/minecraft/util/ChatComponentText").getConstructor(String.class).newInstance(p[3]));
            infos.put(id, i);
        }

        // what Prism reads
        prism.core.game.GameData data = new prism.core.game.GameData("notch", game, () -> mc, new prism.api.Logger() {
            public void info(String s) { System.out.println(s); }
            public void warn(String s) { System.out.println("WARN " + s); }
            public void error(String s, Throwable t) { System.out.println("ERROR " + s); if (t != null) t.printStackTrace(System.out); }
        }, () -> { });
        prism.api.game.LocalPlayer p = data.player();
        System.out.println("me " + (p == null ? null : p.name() + " " + p + " health=" + p.health() + "/" + p.maxHealth()
                + " food=" + p.food() + " xp=" + p.xpLevel() + " slot=" + p.hotbarSlot() + " mode=" + p.gameMode()
                + " held=" + p.heldItem() + " team=" + team(p.team())));
        prism.api.game.World w = data.world();
        System.out.println("world dim=" + w.dimension() + " time=" + w.time() + " players=" + w.players().size());
        for (prism.api.game.Player o : w.players())
            System.out.println("player " + o + " uuid=" + o.uuid() + " team=" + team(o.team()) + " sneaking=" + o.sneaking()
                    + " health=" + o.health() + " held=" + o.heldItem() + " armor=" + o.armor());
        StringBuilder ents = new StringBuilder();
        for (prism.api.game.Entity e : w.entities()) {
            ents.append(e.type());
            if (!e.customName().isEmpty()) ents.append("[").append(e.customName()).append("]");
            if (e.item() != null) ents.append("[").append(e.item()).append("]");
            if (e instanceof prism.api.game.Player) ents.append("[").append(((prism.api.game.Player) e).name())
                    .append(((prism.api.game.Player) e).inTabList() ? " listed" : " fake").append("]");
            ents.append(" ");
        }
        System.out.println("entities " + ents);
        System.out.println("blocks " + w.blockAt(10, 64, 0) + " | " + w.blockAt(11, 64, 0) + " | " + w.blockAt(500, 64, 500));
        System.out.println("inventory " + p.inventory().size() + " 2=" + p.inventory().get(2) + " 35=" + p.inventory().get(35) + " 0=" + p.inventory().get(0));
        prism.api.game.Item i = w.player("alice").heldItem();
        System.out.println("item " + i.id() + " name=" + i.name() + " enchanted=" + i.enchanted() + " lore=" + i.lore());
        StringBuilder tab = new StringBuilder();
        for (prism.api.game.TabEntry t : data.tabList()) tab.append(t.displayName()).append(' ').append(t.ping()).append(' ').append(t.gameMode()).append(" | ");
        System.out.println("tab " + tab);
        System.out.println("sidebar " + data.sidebar().title() + " " + data.sidebar().lines());
    }

    static String team(prism.api.game.Team t) { return t == null ? "none" : t.name() + "/" + t.color(); }

    static Object player(Object world, String name, double x, double y, double z) throws Exception {
        Class<?> profileClass = game.loadClass("com.mojang.authlib.GameProfile");
        Object profile = profileClass.getConstructor(UUID.class, String.class).newInstance(UUID.nameUUIDFromBytes(name.getBytes()), name);
        Object p = cls("net/minecraft/client/entity/EntityOtherPlayerMP").getConstructor(cls("net/minecraft/world/World"), profileClass)
                .newInstance(world, profile);
        set(p, "net/minecraft/entity/Entity", "posX", x);
        set(p, "net/minecraft/entity/Entity", "posY", y);
        set(p, "net/minecraft/entity/Entity", "posZ", z);
        @SuppressWarnings("unchecked") List<Object> players = (List<Object>) get(world, "net/minecraft/world/World", "playerEntities");
        players.add(p);
        return p;
    }

    static Object stack(String id) throws Exception {
        Object item = call(null, "net/minecraft/item/Item", "getByNameOrId", id);
        return cls("net/minecraft/item/ItemStack").getConstructor(cls("net/minecraft/item/Item")).newInstance(item);
    }

    /** Copies a field's raw value (final ones too). */
    static void copyField(Field f, Object from, Object to) {
        long off = unsafe.objectFieldOffset(f);
        Class<?> t = f.getType();
        if (t == int.class) unsafe.putInt(to, off, unsafe.getInt(from, off));
        else if (t == long.class) unsafe.putLong(to, off, unsafe.getLong(from, off));
        else if (t == double.class) unsafe.putDouble(to, off, unsafe.getDouble(from, off));
        else if (t == float.class) unsafe.putFloat(to, off, unsafe.getFloat(from, off));
        else if (t == boolean.class) unsafe.putBoolean(to, off, unsafe.getBoolean(from, off));
        else if (t == byte.class) unsafe.putByte(to, off, unsafe.getByte(from, off));
        else if (t == short.class) unsafe.putShort(to, off, unsafe.getShort(from, off));
        else if (t == char.class) unsafe.putChar(to, off, unsafe.getChar(from, off));
        else unsafe.putObject(to, off, unsafe.getObject(from, off));
    }

    // ------------------------------------------------------------------ names

    static void loadMappings(String stable, String srg) throws Exception {
        Map<String, String> mcp = new HashMap<>();
        for (String file : new String[] {"fields.csv", "methods.csv"})
            try (BufferedReader r = new BufferedReader(new FileReader(new File(stable, file)))) {
                for (String l; (l = r.readLine()) != null; ) {
                    String[] p = l.split(",", 3);
                    if (p.length >= 2) mcp.put(p[0], p[1]);
                }
            }
        try (BufferedReader r = new BufferedReader(new FileReader(new File(srg, "joined.srg")))) {
            for (String l; (l = r.readLine()) != null; ) {
                String[] p = l.trim().split(" ");
                if (p[0].equals("CL:")) notchClass.put(p[2], p[1]);
                else if (p[0].equals("FD:")) {
                    String owner = p[2].substring(0, p[2].lastIndexOf('/')), s = p[2].substring(p[2].lastIndexOf('/') + 1);
                    fields.computeIfAbsent(owner + " " + mcp.getOrDefault(s, s), k -> new ArrayList<>())
                            .add(new String[] {p[1].substring(p[1].lastIndexOf('/') + 1)});
                } else if (p[0].equals("MD:")) {
                    String owner = p[3].substring(0, p[3].lastIndexOf('/')), s = p[3].substring(p[3].lastIndexOf('/') + 1);
                    methods.computeIfAbsent(owner + " " + mcp.getOrDefault(s, s), k -> new ArrayList<>())
                            .add(new String[] {p[1].substring(p[1].lastIndexOf('/') + 1), p[2]});
                }
            }
        }
    }

    static Class<?> cls(String deobf) throws ClassNotFoundException {
        return Class.forName(notchClass.get(deobf).replace('/', '.'), true, game);
    }

    static Object alloc(String deobf) throws Exception { return unsafe.allocateInstance(cls(deobf)); }

    static Field field(String owner, String name) throws Exception {
        List<String[]> l = fields.get(owner + " " + name);
        if (l == null) throw new IllegalArgumentException("no field " + owner + " " + name);
        Field f = cls(owner).getDeclaredField(l.get(0)[0]);
        f.setAccessible(true);
        return f;
    }

    static Object get(Object on, String owner, String name) throws Exception { return field(owner, name).get(on); }

    static Object getStatic(String owner, String name) throws Exception { return field(owner, name).get(null); }

    static void set(Object on, String owner, String name, Object v) throws Exception {
        Field f = field(owner, name);
        if (Modifier.isFinal(f.getModifiers())) {   // final fields are written directly
            long off = unsafe.objectFieldOffset(f);
            if (f.getType() == int.class) unsafe.putInt(on, off, (Integer) v);
            else if (f.getType() == long.class) unsafe.putLong(on, off, (Long) v);
            else unsafe.putObject(on, off, v);
        } else f.set(on, v);
    }

    static void setStatic(String owner, String name, Object v) throws Exception {
        Field f = field(owner, name);
        unsafe.putObject(unsafe.staticFieldBase(f), unsafe.staticFieldOffset(f), v);
    }

    /** Calls the method with this MCP name and as many parameters as arguments (first match up the hierarchy). */
    static Object call(Object on, String owner, String name, Object... args) throws Exception {
        List<String[]> l = methods.get(owner + " " + name);
        if (l == null) throw new IllegalArgumentException("no method " + owner + " " + name);
        for (Class<?> c = cls(owner); c != null; c = c.getSuperclass())
            for (Method m : c.getDeclaredMethods())
                for (String[] n : l)
                    if (m.getName().equals(n[0]) && m.getParameterCount() == args.length && desc(m).equals(n[1])) {
                        m.setAccessible(true);
                        return m.invoke(on, args);
                    }
        throw new IllegalStateException("can't call " + owner + " " + name);
    }

    static String desc(Method m) {
        StringBuilder b = new StringBuilder("(");
        for (Class<?> p : m.getParameterTypes()) b.append(d(p));
        return b.append(')').append(d(m.getReturnType())).toString();
    }

    static String d(Class<?> c) {
        if (c.isArray()) return "[" + d(c.getComponentType());
        if (c == void.class) return "V";
        if (c == int.class) return "I";
        if (c == boolean.class) return "Z";
        if (c == float.class) return "F";
        if (c == double.class) return "D";
        if (c == long.class) return "J";
        if (c == byte.class) return "B";
        if (c == short.class) return "S";
        if (c == char.class) return "C";
        return "L" + c.getName().replace('.', '/') + ";";
    }
}
