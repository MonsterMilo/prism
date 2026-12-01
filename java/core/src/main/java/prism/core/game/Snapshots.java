package prism.core.game;

import java.util.Collections;
import java.util.List;
import java.util.UUID;

import prism.api.game.GameMode;
import prism.api.game.Item;
import prism.api.game.LocalPlayer;
import prism.api.game.Player;
import prism.api.game.Sidebar;
import prism.api.game.TabEntry;
import prism.api.game.Team;
import prism.api.game.Text;
import prism.api.game.World;

/** The immutable values handed to plugins. */
final class Snapshots {
    private Snapshots() {}

    static final class ItemSnap implements Item {
        final String id, name;
        final int count, damage;
        final boolean enchanted;
        final List<String> lore;

        ItemSnap(String id, int count, int damage, String name, boolean enchanted, List<String> lore) {
            this.id = id;
            this.count = count;
            this.damage = damage;
            this.name = name;
            this.enchanted = enchanted;
            this.lore = Collections.unmodifiableList(lore);
        }

        @Override public String id() { return id; }
        @Override public int count() { return count; }
        @Override public int damage() { return damage; }
        @Override public String name() { return name; }
        @Override public boolean enchanted() { return enchanted; }
        @Override public List<String> lore() { return lore; }
        @Override public String toString() { return count + "x " + id + (damage != 0 ? ":" + damage : "") + " " + Text.plain(name); }
    }

    static final class TeamSnap implements Team {
        final String name, prefix, suffix;

        TeamSnap(String name, String prefix, String suffix) {
            this.name = name;
            this.prefix = prefix == null ? "" : prefix;
            this.suffix = suffix == null ? "" : suffix;
        }

        @Override public String name() { return name; }
        @Override public String prefix() { return prefix; }
        @Override public String suffix() { return suffix; }
        @Override public char color() { return Text.lastColor(prefix); }
        @Override public String toString() { return "Team " + name; }
    }

    /** Fields shared by other players and you. */
    static class PlayerSnap implements Player {
        String name;
        UUID uuid;
        int entityId;
        double x, y, z;
        float yaw, pitch, health;
        boolean onGround, sneaking, sprinting, invisible;
        Item heldItem;
        List<Item> armor;
        Team team;

        @Override public String name() { return name; }
        @Override public UUID uuid() { return uuid; }
        @Override public int entityId() { return entityId; }
        @Override public double x() { return x; }
        @Override public double y() { return y; }
        @Override public double z() { return z; }
        @Override public float yaw() { return yaw; }
        @Override public float pitch() { return pitch; }
        @Override public float health() { return health; }
        @Override public boolean onGround() { return onGround; }
        @Override public boolean sneaking() { return sneaking; }
        @Override public boolean sprinting() { return sprinting; }
        @Override public boolean invisible() { return invisible; }
        @Override public Item heldItem() { return heldItem; }
        @Override public List<Item> armor() { return armor; }
        @Override public Team team() { return team; }
        @Override public String toString() { return String.format("%s (%.1f, %.1f, %.1f)", name, x, y, z); }
    }

    static final class LocalSnap extends PlayerSnap implements LocalPlayer {
        float maxHealth, absorption, saturation;
        int food, xpLevel, hotbarSlot;
        GameMode gameMode;

        @Override public float maxHealth() { return maxHealth; }
        @Override public float absorption() { return absorption; }
        @Override public int food() { return food; }
        @Override public float saturation() { return saturation; }
        @Override public int xpLevel() { return xpLevel; }
        @Override public int hotbarSlot() { return hotbarSlot; }
        @Override public GameMode gameMode() { return gameMode; }
    }

    static final class TabSnap implements TabEntry {
        final String name, displayName;
        final UUID uuid;
        final int ping;
        final GameMode gameMode;
        final Team team;

        TabSnap(String name, UUID uuid, String displayName, int ping, GameMode gameMode, Team team) {
            this.name = name;
            this.uuid = uuid;
            this.displayName = displayName;
            this.ping = ping;
            this.gameMode = gameMode;
            this.team = team;
        }

        @Override public String name() { return name; }
        @Override public UUID uuid() { return uuid; }
        @Override public String displayName() { return displayName; }
        @Override public int ping() { return ping; }
        @Override public GameMode gameMode() { return gameMode; }
        @Override public Team team() { return team; }
        @Override public String toString() { return Text.plain(displayName) + " " + ping + "ms"; }
    }

    static final class SidebarSnap implements Sidebar {
        final String title;
        final List<String> lines;

        SidebarSnap(String title, List<String> lines) {
            this.title = title;
            this.lines = Collections.unmodifiableList(lines);
        }

        @Override public String title() { return title; }
        @Override public List<String> lines() { return lines; }
        @Override public String toString() { return Text.plain(title) + " " + lines.size() + " lines"; }
    }

    static final class WorldSnap implements World {
        final List<Player> players;
        final int dimension;
        final long time;

        WorldSnap(List<Player> players, int dimension, long time) {
            this.players = Collections.unmodifiableList(players);
            this.dimension = dimension;
            this.time = time;
        }

        @Override public List<Player> players() { return players; }
        @Override public int dimension() { return dimension; }
        @Override public long time() { return time; }

        @Override
        public Player player(String name) {
            for (Player p : players) if (p.name().equalsIgnoreCase(name)) return p;
            return null;
        }
    }
}
