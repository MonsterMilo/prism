package prism.core.game;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import prism.api.Logger;
import prism.api.game.Block;
import prism.api.game.Entity;
import prism.api.game.GameMode;
import prism.api.game.Item;
import prism.api.game.LocalPlayer;
import prism.api.game.Player;
import prism.api.game.Sidebar;
import prism.api.game.TabEntry;
import prism.api.game.Team;
import prism.api.game.World;
import prism.core.game.Snapshots.BlockSnap;
import prism.core.game.Snapshots.EntitySnap;
import prism.core.game.Snapshots.ItemSnap;
import prism.core.game.Snapshots.LocalSnap;
import prism.core.game.Snapshots.PlayerSnap;
import prism.core.game.Snapshots.SidebarSnap;
import prism.core.game.Snapshots.TabSnap;
import prism.core.game.Snapshots.TeamSnap;
import prism.core.game.Snapshots.WorldSnap;

/**
 * Reads the game's state into snapshots for plugins. Client thread only (the caller checks).
 * If something can't be read on this client, it's logged once and that part returns null or empty.
 */
public final class GameData {
    private final Mapped m;
    private final Supplier<Object> minecraft;
    private final Logger log;
    private final Runnable checkThread;
    private final java.util.Set<String> failed = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** {@code checkThread} throws if a block is read off the client thread (blocks are read when asked for). */
    public GameData(String mappings, ClassLoader loader, Supplier<Object> minecraft, Logger log, Runnable checkThread) {
        this.m = new Mapped(mappings, loader);
        this.minecraft = minecraft;
        this.log = log;
        this.checkThread = checkThread;
    }

    /** What the game is playing as right now (changes with every new world and respawn), or null. */
    public Object identity() {
        try {
            Object mc = minecraft.get();
            Object p = mc == null ? null : m.get("Minecraft#thePlayer", mc);
            return p != null ? p : mc == null ? null : m.get("Minecraft#theWorld", mc);
        } catch (Throwable t) {
            return null;
        }
    }

    public LocalPlayer player() {
        return safe("player", null, () -> {
            Object mc = minecraft.get();
            Object p = m.get("Minecraft#thePlayer", mc);
            Object world = m.get("Minecraft#theWorld", mc);
            if (p == null || world == null) return null;
            LocalSnap s = new LocalSnap();
            Map<UUID, String> tab = tabNames(mc);
            fill(s, p, m.call("World#getScoreboard", world), tab.keySet());
            String shown = s.uuid == null ? null : tab.get(s.uuid);
            s.shownName = shown != null ? shown : s.name;
            s.maxHealth = (Float) m.call("EntityLivingBase#getMaxHealth", p);
            s.absorption = (Float) m.call("EntityLivingBase#getAbsorptionAmount", p);
            Object food = m.call("EntityPlayer#getFoodStats", p);
            s.food = (Integer) m.call("FoodStats#getFoodLevel", food);
            s.saturation = (Float) m.call("FoodStats#getSaturationLevel", food);
            s.xpLevel = (Integer) m.get("EntityPlayer#experienceLevel", p);
            Object inv = m.get("EntityPlayer#inventory", p);
            s.hotbarSlot = (Integer) m.get("InventoryPlayer#currentItem", inv);
            Object main = m.get("InventoryPlayer#mainInventory", inv);
            Item[] items = new Item[36];
            for (int i = 0; main != null && i < 36 && i < Array.getLength(main); i++) items[i] = item(Array.get(main, i));
            s.inventory = Collections.unmodifiableList(Arrays.asList(items));
            s.gameMode = mode(m.call("PlayerControllerMP#getCurrentGameType", m.get("Minecraft#playerController", mc)));
            s.effects = effects(p);
            return s;
        });
    }

    /** 1.8's potion ids, by number. */
    private static final String[] POTIONS = {null, "speed", "slowness", "haste", "mining_fatigue", "strength", "instant_health",
            "instant_damage", "jump_boost", "nausea", "regeneration", "resistance", "fire_resistance", "water_breathing",
            "invisibility", "blindness", "night_vision", "hunger", "weakness", "poison", "wither", "health_boost",
            "absorption", "saturation"};

    private List<prism.api.game.Effect> effects(Object player) {
        Object all = m.call("EntityLivingBase#getActivePotionEffects", player);
        if (!(all instanceof java.util.Collection) || ((java.util.Collection<?>) all).isEmpty()) return Collections.emptyList();
        List<prism.api.game.Effect> out = new ArrayList<>();
        for (Object e : ((java.util.Collection<?>) all).toArray()) {
            int id = (Integer) m.call("PotionEffect#getPotionID", e);
            String name = id > 0 && id < POTIONS.length ? POTIONS[id] : "effect_" + id;
            out.add(new prism.api.game.Effect(name, (Integer) m.call("PotionEffect#getAmplifier", e),
                    (Integer) m.call("PotionEffect#getDuration", e)));
        }
        return Collections.unmodifiableList(out);
    }

    public World world() {
        return safe("world", null, () -> {
            Object mc = minecraft.get();
            Object world = m.get("Minecraft#theWorld", mc);
            if (world == null) return null;
            Object scoreboard = m.call("World#getScoreboard", world);
            Set<UUID> tab = tabNames(mc).keySet();
            Map<Object, PlayerSnap> seen = new IdentityHashMap<>();
            List<Player> players = new ArrayList<>();
            for (Object e : ((List<?>) m.get("World#playerEntities", world)).toArray()) {
                PlayerSnap s = new PlayerSnap();
                try {
                    fill(s, e, scoreboard, tab);
                } catch (Throwable t) {
                    skipped(t);   // one odd entity (e.g. a client's own type) doesn't hide the world
                    continue;
                }
                seen.put(e, s);
                players.add(s);
            }
            List<Entity> entities = new ArrayList<>();
            Class<?> playerClass = m.cls("EntityPlayer");
            for (Object e : ((List<?>) m.get("World#loadedEntityList", world)).toArray()) {
                EntitySnap s = seen.get(e);
                if (s == null) {
                    try {
                        if (playerClass.isInstance(e)) {
                            PlayerSnap p = new PlayerSnap();
                            fill(p, e, scoreboard, tab);
                            s = p;
                        } else {
                            s = new EntitySnap();
                            fillEntity(s, e);
                        }
                    } catch (Throwable t) {
                        skipped(t);
                        continue;
                    }
                }
                entities.add(s);
            }
            Object provider = m.get("World#provider", world);
            int dimension = provider == null ? 0 : (Integer) m.call("WorldProvider#getDimensionId", provider);
            java.lang.ref.WeakReference<Object> ref = new java.lang.ref.WeakReference<>(world);
            return new WorldSnap(players, entities, dimension, (Long) m.call("World#getWorldTime", world),
                    (x, y, z) -> blockAt(ref.get(), x, y, z));
        });
    }

    private Block blockAt(Object world, int x, int y, int z) {
        checkThread.run();
        Block air = new BlockSnap("minecraft:air", 0, x, y, z);
        if (world == null || world != m.get("Minecraft#theWorld", minecraft.get())) return air;   // that world is gone
        return safe("blocks", air, () -> {
            Object pos = m.construct("BlockPos", new Class<?>[] {int.class, int.class, int.class}, x, y, z);
            Object state = m.call("World#getBlockState", world, pos);
            Object block = m.call("IBlockState#getBlock", state);
            if (block == null) return air;
            Object id = m.call("RegistryNamespaced#getNameForObject", m.getStatic("Block#blockRegistry"), block);
            return new BlockSnap(String.valueOf(id), (Integer) m.call("Block#getMetaFromState", block, state), x, y, z);
        });
    }

    /** Sorted like the game's tab list: spectators last, then by team name, then by name; at most 80. */
    public List<TabEntry> tabList() {
        return safe("tab list", Collections.<TabEntry>emptyList(), () -> {
            Object p = m.get("Minecraft#thePlayer", minecraft.get());
            Object net = m.get("EntityPlayerSP#sendQueue", p);
            if (net == null) return Collections.<TabEntry>emptyList();
            List<TabSnap> out = new ArrayList<>();
            for (Object info : ((Collection<?>) m.call("NetHandlerPlayClient#getPlayerInfoMap", net)).toArray()) {
                out.add(tabSnap(info));
            }
            out.sort((a, b) -> {
                int c = Boolean.compare(a.gameMode == GameMode.SPECTATOR, b.gameMode == GameMode.SPECTATOR);
                if (c == 0) c = (a.team == null ? "" : a.team.name()).compareTo(b.team == null ? "" : b.team.name());
                return c != 0 ? c : a.name.compareTo(b.name);
            });
            return Collections.<TabEntry>unmodifiableList(new ArrayList<>(out.subList(0, Math.min(80, out.size()))));
        });
    }

    private TabSnap tabSnap(Object info) {
        Object profile = m.call("NetworkPlayerInfo#getGameProfile", info);
        String name = profileName(profile);
        Team team = team(m.call("NetworkPlayerInfo#getPlayerTeam", info));
        Object display = m.call("NetworkPlayerInfo#getDisplayName", info);
        String shown = display != null ? (String) m.call("IChatComponent#getFormattedText", display)
                : team == null ? name : team.prefix() + name + team.suffix();
        return new TabSnap(name, profileId(profile), shown, (Integer) m.call("NetworkPlayerInfo#getResponseTime", info),
                mode(m.call("NetworkPlayerInfo#getGameType", info)), team, () -> textures(profile));
    }

    /** One player's tab entry by exact name (also past the 80 {@link #tabList} gives), or null. */
    public TabEntry tabEntry(String name) {
        return safe("tab entry", null, () -> {
            Object p = m.get("Minecraft#thePlayer", minecraft.get());
            Object net = p == null ? null : m.get("EntityPlayerSP#sendQueue", p);
            if (net == null) return null;
            Object info = m.call("NetHandlerPlayClient#getPlayerInfo(Ljava/lang/String;)Lnet/minecraft/client/network/NetworkPlayerInfo;", net, name);
            return info == null ? null : tabSnap(info);
        });
    }

    /** Like the game draws it: the 15 highest scores, highest first, hidden "#" entries left out. */
    public Sidebar sidebar() {
        return safe("sidebar", null, () -> {
            Object world = m.get("Minecraft#theWorld", minecraft.get());
            Object scoreboard = m.call("World#getScoreboard", world);
            Object objective = m.call("Scoreboard#getObjectiveInDisplaySlot", scoreboard, 1);
            if (objective == null) return null;
            List<String> names = new ArrayList<>();
            for (Object score : ((Collection<?>) m.call("Scoreboard#getSortedScores", scoreboard, objective)).toArray()) {
                String n = (String) m.call("Score#getPlayerName", score);
                if (n != null && !n.startsWith("#")) names.add(n);
            }
            List<String> lines = new ArrayList<>();
            for (int i = names.size() - 1; i >= Math.max(0, names.size() - 15); i--) {
                String n = names.get(i);
                Object t = m.call("Scoreboard#getPlayersTeam", scoreboard, n);
                lines.add(t == null ? n : str(m.call("ScorePlayerTeam#getColorPrefix", t)) + n
                        + str(m.call("ScorePlayerTeam#getColorSuffix", t)));
            }
            return new SidebarSnap((String) m.call("ScoreObjective#getDisplayName", objective), lines);
        });
    }

    /** The scoreboard's values under players' names (display slot 2), by name. */
    public Map<String, Integer> belowNames() {
        return safe("numbers under names", Collections.<String, Integer>emptyMap(), () -> {
            Object world = m.get("Minecraft#theWorld", minecraft.get());
            Object scoreboard = world == null ? null : m.call("World#getScoreboard", world);
            Object objective = scoreboard == null ? null : m.call("Scoreboard#getObjectiveInDisplaySlot", scoreboard, 2);
            if (objective == null) return Collections.<String, Integer>emptyMap();
            Map<String, Integer> out = new java.util.LinkedHashMap<>();
            for (Object score : ((Collection<?>) m.call("Scoreboard#getSortedScores", scoreboard, objective)).toArray()) {
                String n = (String) m.call("Score#getPlayerName", score);
                if (n != null) out.put(n, (Integer) m.call("Score#getScorePoints", score));
            }
            return Collections.unmodifiableMap(out);
        });
    }

    /** The open chest-like menu, or null. */
    public prism.api.screen.Container container() {
        return safe("container", null, () -> containerOf(m.get("Minecraft#currentScreen", minecraft.get())));
    }

    /** A screen's chest menu (a GuiChest), or null for any other screen. */
    public MenuSnap containerOf(Object screen) {
        if (screen == null || !m.cls("GuiChest").isInstance(screen)) return null;
        Object lower = m.get("GuiChest#lowerChestInventory", screen);
        Object name = lower == null ? null : m.call("IWorldNameable#getDisplayName", lower);
        List<Item> items = new ArrayList<>();
        List<int[]> at = new ArrayList<>();
        Object container = m.get("GuiContainer#inventorySlots", screen);
        for (Object slot : ((List<?>) m.get("Container#inventorySlots", container)).toArray()) {
            if (m.get("Slot#inventory", slot) != lower) continue;
            items.add(item(m.call("Slot#getStack", slot)));
            at.add(new int[] {(Integer) m.get("Slot#xDisplayPosition", slot), (Integer) m.get("Slot#yDisplayPosition", slot)});
        }
        MenuSnap c = new MenuSnap();
        c.title = name == null ? "" : (String) m.call("IChatComponent#getFormattedText", name);
        c.items = items.toArray(new Item[0]);
        c.xs = new int[at.size()];
        c.ys = new int[at.size()];
        for (int i = 0; i < at.size(); i++) {
            c.xs[i] = at.get(i)[0];
            c.ys[i] = at.get(i)[1];
        }
        return c;
    }

    // ------------------------------------------------------------------ pieces

    private void fillEntity(EntitySnap s, Object e) {
        s.uuid = (UUID) m.call("Entity#getUniqueID", e);
        s.entityId = (Integer) m.call("Entity#getEntityId", e);
        s.x = (Double) m.get("Entity#posX", e);
        s.y = (Double) m.get("Entity#posY", e);
        s.z = (Double) m.get("Entity#posZ", e);
        s.yaw = (Float) m.get("Entity#rotationYaw", e);
        s.pitch = (Float) m.get("Entity#rotationPitch", e);
        s.invisible = (Boolean) m.call("Entity#isInvisible", e);
        s.customName = str(m.call("Entity#getCustomNameTag", e));
        String type = (String) m.callStatic("EntityList#getEntityString", e);
        if (type == null) type = m.cls("EntityPlayer").isInstance(e) ? "Player" : "Unknown";
        s.type = type;
        if (m.cls("EntityItem").isInstance(e)) s.item = item(m.call("EntityItem#getEntityItem", e));
    }

    private void fill(PlayerSnap s, Object e, Object scoreboard, Set<UUID> tab) {
        fillEntity(s, e);
        Object profile = m.call("EntityPlayer#getGameProfile", e);
        s.name = profileName(profile);
        s.inTabList = tab.contains(s.uuid);
        s.npc = !s.inTabList || looksMadeUp(s.uuid, s.name);
        s.onGround = (Boolean) m.get("Entity#onGround", e);
        s.health = (Float) m.call("EntityLivingBase#getHealth", e);
        s.sneaking = (Boolean) m.call("Entity#isSneaking", e);
        s.sprinting = (Boolean) m.call("Entity#isSprinting", e);
        s.heldItem = item(m.call("EntityLivingBase#getHeldItem", e));
        Object armor = m.get("InventoryPlayer#armorInventory", m.get("EntityPlayer#inventory", e));
        Item[] a = new Item[4];   // the game keeps boots first
        for (int i = 0; armor != null && i < 4 && i < Array.getLength(armor); i++) a[3 - i] = item(Array.get(armor, i));
        s.armor = Collections.unmodifiableList(Arrays.asList(a));
        s.team = scoreboard == null || s.name == null ? null : team(m.call("Scoreboard#getPlayersTeam", scoreboard, s.name));
    }

    /** The tab list's names by UUID. */
    private Map<UUID, String> tabNames(Object mc) {
        Map<UUID, String> ids = new java.util.HashMap<>();
        Object net = m.get("EntityPlayerSP#sendQueue", m.get("Minecraft#thePlayer", mc));
        if (net == null) return ids;
        for (Object info : ((Collection<?>) m.call("NetHandlerPlayClient#getPlayerInfoMap", net)).toArray()) {
            Object profile = m.call("NetworkPlayerInfo#getGameProfile", info);
            UUID id = profileId(profile);
            if (id != null) ids.put(id, profileName(profile));
        }
        return ids;
    }

    /** An ItemStack as a plugin's {@link Item} (null for none). Any thread: it only reads the stack. */
    public Item itemOf(Object stack) { return item(stack); }

    private Item item(Object stack) {
        if (stack == null) return null;
        Object item = m.call("ItemStack#getItem", stack);
        if (item == null) return null;
        Object id = m.call("RegistryNamespaced#getNameForObject", m.getStatic("Item#itemRegistry"), item);
        List<String> lore = new ArrayList<>(), pages = new ArrayList<>();
        Object tag = m.call("ItemStack#getTagCompound", stack);
        if (tag != null) {
            strings(m.call("NBTTagCompound#getTagList", m.call("NBTTagCompound#getCompoundTag", tag, "display"), "Lore", 8), lore);
            String name = String.valueOf(id);
            // a book's pages: a list of strings (type 8) under "pages"
            if (name.endsWith("written_book") || name.endsWith("writable_book")) strings(m.call("NBTTagCompound#getTagList", tag, "pages", 8), pages);
        }
        return new ItemSnap(String.valueOf(id), (Integer) m.get("ItemStack#stackSize", stack),
                (Integer) m.call("ItemStack#getMetadata", stack), (String) m.call("ItemStack#getDisplayName", stack),
                (Boolean) m.call("ItemStack#isItemEnchanted", stack), lore, pages);
    }

    private void strings(Object list, List<String> out) {
        int n = list == null ? 0 : (Integer) m.call("NBTTagList#tagCount", list);
        for (int i = 0; i < n; i++) out.add((String) m.call("NBTTagList#getStringTagAt", list, i));
    }

    private Team team(Object t) {
        if (t == null) return null;
        return new TeamSnap((String) m.call("ScorePlayerTeam#getRegisteredName", t),
                (String) m.call("ScorePlayerTeam#getColorPrefix", t), (String) m.call("ScorePlayerTeam#getColorSuffix", t));
    }

    private GameMode mode(Object type) {
        return type == null ? GameMode.UNKNOWN : GameMode.byId((Integer) m.call("WorldSettings.GameType#getID", type));
    }

    // authlib's GameProfile keeps its names in every client
    private static String profileName(Object profile) { return (String) profileCall(profile, "getName"); }

    private static UUID profileId(Object profile) { return (UUID) profileCall(profile, "getId"); }

    /** The profile's "textures" property value (authlib's PropertyMap is a Guava Multimap), or null. */
    private static String textures(Object profile) {
        try {
            Object props = method(profile.getClass(), "getProperties").invoke(profile);
            if (props == null) return null;
            for (Object p : (java.util.Collection<?>) method(props.getClass(), "get", Object.class).invoke(props, "textures")) {
                Object v = method(p.getClass(), "getValue").invoke(p);
                if (v instanceof String) return (String) v;
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            // no skin data on this client: plugins see null
        }
        return null;
    }

    /** Methods by class and name, so each is looked up once (these run for every player, every tick). */
    private static final Map<String, Method> METHODS = new java.util.concurrent.ConcurrentHashMap<>();

    private static Method method(Class<?> c, String name, Class<?>... params) throws NoSuchMethodException {
        String key = c.getName() + "#" + name + params.length;
        Method x = METHODS.get(key);
        if (x == null) {
            x = c.getMethod(name, params);
            x.setAccessible(true);
            METHODS.put(key, x);
        }
        return x;
    }

    private static Object profileCall(Object profile, String method) {
        if (profile == null) return null;
        try {
            return method(profile.getClass(), method).invoke(profile);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("GameProfile." + method + " failed", e);
        }
    }

    private static String str(Object o) { return o == null ? "" : (String) o; }

    private interface Read<T> { T get() throws Exception; }

    private static final java.util.regex.Pattern RANDOM_NAME = java.util.regex.Pattern.compile("[a-z0-9]{10}");

    /** Hypixel's NPCs and bots: version 2 UUIDs (real accounts are version 4) with random lowercase names. */
    static boolean looksMadeUp(UUID uuid, String name) {
        return uuid != null && uuid.version() == 2 && name != null && RANDOM_NAME.matcher(name).matches();
    }

    private void skipped(Throwable t) {
        if (failed.add("entity")) log.error("can't read an entity on this client (left out)", t);
    }

    private <T> T safe(String what, T fallback, Read<T> read) {
        try {
            return read.get();
        } catch (Throwable t) {
            if (failed.add(what)) log.error("can't read the " + what + " on this client", t);
            return fallback;
        }
    }
}
