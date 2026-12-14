package prism.builtin.lobby;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import prism.api.Plugin;
import prism.api.PluginContext;
import prism.api.Scheduler;
import prism.api.alert.AlertKind;
import prism.api.alert.Route;
import prism.api.chat.Style;
import prism.api.command.Command;
import prism.api.event.ChatReceiveEvent;
import prism.api.event.LocationEvent;
import prism.api.lobby.PregameEvent;
import prism.api.event.TickEvent;
import prism.api.game.Player;
import prism.api.game.TabEntry;
import prism.api.hypixel.Location;
import prism.api.settings.Section;
import prism.api.settings.Setting;

/**
 * Pregame: the parties that join your Bed Wars pregame lobby, nicks among them, Auto Dodge, and the
 * sniper finder ({@link Snipers}).
 *
 * <p>How parties are told apart (from Party Counter's recorded lobbies): a party's join lines come
 * a few ms apart, separate parties 50 ms or more. Pregame names are scrambled and every pregame
 * UUID is a random version 2, so nobody can be named there. A nick's join line has a different
 * scrambled name than its tab entry, which a real player's never has.
 *
 * <p>Your own party is read from Hypixel's Mod API and its party messages; no command is sent for
 * it. Everything here runs on the client thread.
 */
public final class LobbyPlugin implements Plugin {
    private static final String[] WINDOWS = {"50 ms", "75 ms", "100 ms", "150 ms", "200 ms", "300 ms"};
    private static final String[] PARTY_SIZES = {"2+", "3+", "4+"};
    private static final String[] COUNTS = {"1+", "2+", "3+", "4+"};
    private static final String[] COMMANDS = {"/l", "/limbo", Requeue.MAP_LIST};

    /** A party's quit lines can be ~150 ms apart. */
    private static final long QUIT_GAP = 400;
    /** No dodge this close to the start, so the command never lands after it. */
    private static final long CUTOFF = 2000;
    /** After the dodge command: no world change this long after means it didn't go through. */
    private static final long DODGE_CHECK = 2000, DODGE_RETRY = 3000;
    private static final int DODGE_TRIES = 3;
    /** Hypixel's command limit: nothing is sent until this long after its "slow down". */
    private static final long SLOW_WAIT = 6000;
    private static final int SLOW_TRIES = 3;
    /** Your whole party has this long after your join line to arrive. */
    private static final long PARTY_WAIT = 2000;
    private static final int SPLIT_DODGES = 2;
    /** A world change within this long of the last dodge continues the row. */
    private static final long ROW = 15 * 60_000L;
    /** A leaver's tab entry goes within ~100 ms of their quit line, before or after it (185 of 185 in Milo's recordings). */
    static final long TAB_GONE = 250;
    /** The Dodge alert's sound plays this long after the world change. */
    private static final long DODGE_SOUND_DELAY = 750;

    private static final Pattern JOIN = Pattern.compile("^(\\S{1,40}) has joined \\((\\d+)/(\\d+)\\)!$");
    private static final Pattern QUIT = Pattern.compile("^(\\S{1,40}) has quit!$");
    private static final Pattern COUNTDOWN = Pattern.compile("^The game starts in (\\d+) seconds?!$");
    private static final String CANCEL = "We don't have enough players! Start cancelled.";
    private static final String START = "Protect your bed and destroy the enemy beds.";
    private static final Pattern COOLDOWN = Pattern.compile(
            "^(Command Failed: This command is on cooldown|You are sending commands too fast|Please slow down|Slow down).*", Pattern.CASE_INSENSITIVE);
    private static final Pattern COOLDOWN_SECS = Pattern.compile("in (\\d+(?:\\.\\d+)?) seconds?", Pattern.CASE_INSENSITIVE);
    private static final Pattern SLOW = Pattern.compile("^Woah there, slow down!?$", Pattern.CASE_INSENSITIVE);
    private static final String RANK = "(?:\\[[^\\]]+\\] )?";
    private static final Pattern[] PARTY_ADD = {
            Pattern.compile("^You have joined " + RANK + "(\\w{1,16})'s party!$"),
            Pattern.compile("^" + RANK + "(\\w{1,16}) joined the party\\.$")};
    private static final Pattern[] PARTY_REMOVE = {
            Pattern.compile("^" + RANK + "(\\w{1,16}) has left the party\\.$"),
            Pattern.compile("^" + RANK + "(\\w{1,16}) has been removed from the party\\.$"),
            Pattern.compile("^Kicked " + RANK + "(\\w{1,16}) because they were offline\\.$"),
            Pattern.compile("^" + RANK + "(\\w{1,16}) was removed from your party because they disconnected\\.?$")};
    private static final Pattern[] PARTY_CLEAR = {
            Pattern.compile("^You left the party\\.$"), Pattern.compile("^You are not currently in a party\\.$"),
            Pattern.compile("^You have been kicked from the party.*"), Pattern.compile("^" + RANK + "\\w{1,16} has disbanded the party!?$"),
            Pattern.compile("^The party was disbanded.*")};
    private static final Pattern PARTY_WITH = Pattern.compile("^You'll be partying with: (.+)$");

    private PluginContext ctx;
    private Setting<Boolean> joins, leaves, nickAlerts, nickLeaves, dodgeOn, partyOn, nickOn, openOn, split, pcDodges, pcCount;
    private Setting<String> window, partyDodge, nickDodge, openDodge, command;
    private Setting<Boolean> tagOn, fullHere;

    // your party (lower-case names, without you), from the Mod API and party messages
    private final Set<String> party = new HashSet<>();
    private int partyCount = -1;   // from the Mod API (you too), -1 = not known
    private boolean asked, answered, askDone;
    private long askAt;

    // dodging, across lobbies
    private long slowUntil, lastDodgeAt, rowStartAt, lobbyAt = System.currentTimeMillis();
    private int splitDodges, dodgeRow, slowTries, dodgeTry;
    private Runnable dodgeNext;
    private AlertKind dodgeAlert;
    /** Why this lobby was dodged, for the Dodge alert. */
    private String dodgeWhy = "";
    private Scheduler.Task dodgeTimer;

    // this lobby
    private int lobbyId;
    private boolean pregame, started, dodged, openDodged, mineWaiting;
    /** A dodge command went out for this lobby. */
    private boolean leaving;
    private long startAt;
    private int count, max, before;
    private final List<String> joinBurst = new ArrayList<>();
    private final List<Long> quitBurst = new ArrayList<>();          // when each quit line came
    private final List<List<String>> laterBursts = new ArrayList<>();
    private final List<Join> joinLines = new ArrayList<>();
    final List<Group> groups = new ArrayList<>();
    private Scheduler.Task joinTimer, quitTimer, partyTimer;
    private PartyWait partyWait;
    private final Set<String> tabSeen = new HashSet<>();          // lower tab names seen in this pregame
    private final Set<String> lastTab = new HashSet<>();
    private final List<Seen> tabGone = new ArrayList<>();          // tab names just taken off (who a quit line is)
    private final Map<String, Integer> entities = new HashMap<>(); // lower pregame name -> entity id
    private final List<Spawn> spawns = new ArrayList<>();
    private final Set<Integer> spawnIds = new HashSet<>();
    private final Set<String> nickJoins = new HashSet<>(), partyNicks = new HashSet<>();
    private final Map<String, String> nickTabs = new HashMap<>();  // a nick's lower tab name -> its lower join name
    private final Set<String> realTab = new HashSet<>();           // your party's real names in tab
    private final Set<String> plainJoins = new HashSet<>();        // lower names whose join line wasn't scrambled: your party

    static final class Join { final String name; final long at; Join(String n, long a) { name = n; at = a; } }
    static final class Seen { final String name; final long at; Seen(String n, long a) { name = n; at = a; } }
    static final class Spawn { final int id; final String name; final long at; Spawn(int i, String n, long a) { id = i; name = n; at = a; } }
    static final class Group {
        final List<String> names; final boolean you;
        Group(List<String> names, boolean you) { this.names = new ArrayList<>(names); this.you = you; }
    }
    private static final class PartyWait { int missing; final Group group; final long until; PartyWait(int m, Group g, long u) { missing = m; group = g; until = u; } }

    /** The sniper finder (its own class: it keeps its own list and checks). */
    private final Snipers snipers = new Snipers();

    @Override
    public void onEnable(PluginContext ctx) {
        this.ctx = ctx;
        Section p = ctx.settings().section("parties", "Party counter").describe("Parties that join your Bed Wars lobby");
        joins = p.toggle("joins", "Party joins", true).describe("Says when a party joins, and how big it is");
        leaves = p.toggle("leaves", "Party leaves", false).describe("Says when a party leaves");
        nickAlerts = p.toggle("nicks", "Nick joins", true).describe("Says when a nick joins");
        nickLeaves = p.toggle("nickleaves", "Nick leaves", true).describe("Says when a nick leaves");
        fullHere = p.toggle("full", "No full party here", true).describe("Says when no full party is already in the lobby");
        window = p.choice("window", "Party window", "100 ms", WINDOWS).describe("Join lines this close together count as one party");

        Section d = ctx.settings().section("dodge", "Auto dodge").describe("Leaves the lobby when one of these joins");
        dodgeOn = d.toggle("on", "Auto dodge", false).describe("Turns on the dodges below");
        partyOn = d.toggle("parties", "Parties", false).describe("Dodges when a party joins").needs(dodgeOn);
        partyDodge = d.choice("partysize", "Party size", "3+", PARTY_SIZES).describe("How big a party it dodges").needs(partyOn);
        nickOn = d.toggle("nicks", "Nicks", false).describe("Dodges when nicks are in the lobby").needs(dodgeOn);
        nickDodge = d.choice("nickcount", "Nick count", "1+", COUNTS).describe("How many nicks it dodges").needs(nickOn);
        openOn = d.toggle("open", "Lobby already had players", false).describe("Dodges when players were in the lobby before you").needs(dodgeOn);
        openDodge = d.choice("opencount", "Players there", "2+", COUNTS).describe("How many players it dodges").needs(openOn);
        split = d.toggle("split", "Party didn't all get in", false).describe("Dodges when your party doesn't all make it in").needs(dodgeOn);
        tagOn = d.toggle("tagged", "Tagged players", false).describe("Dodges when a tagged sniper or cheater talks").needs(dodgeOn);
        command = d.choice("command", "Dodge with", "/l", COMMANDS).describe("The command used to dodge. Map list: a random other map from Map Queue's list (needs Map Queue)").needs(dodgeOn);
        // Turned off mid-dodge: no retry, slow-down resend or party notice goes out after.
        dodgeOn.onChange(v -> ctx.scheduler().runOnClientThread(() -> { if (!dodgeOn()) stopDodge(); }));
        dodgeAlert = ctx.alerts().kind("dodge", "Dodge", 0xFF55FFFF, Route.SOUND).sound("note.pling", 0.8f);

        snipers.timeLeft = this::timeLeft;
        snipers.start(ctx, ctx.settings().section("snipers", "Sniper finder").describe("Known snipers on your mode and map"));

        new Requeue(ctx, ctx.settings().section("requeue", "Auto requeue").describe("Queues the next Bed Wars game for you"));
        Section pc = ctx.settings().section("partychat", "Party chat").describe("Only while you're in a party");
        pcDodges = pc.toggle("dodges", "Dodge notices", false).describe("Says why you dodged in party chat").needs(dodgeOn);
        pcCount = pc.toggle("count", "Dodge count", false).describe("Says how many dodges it took once a game starts").needs(dodgeOn);
        new GameStats(ctx, pc.toggle("gamestats", "Game stats", false).describe("Says your party's kills, finals, beds and deaths when a game ends"));

        ctx.events().on(ChatReceiveEvent.class, this::onChat);
        ctx.events().on(prism.api.tags.PlayerTaggedEvent.class, this::onTagged);
        ctx.events().on(LocationEvent.class, e -> onLocation(e.location()));
        ctx.events().on(TickEvent.class, e -> scan());
        ctx.commands().register(Command.builder("parties")
                .description("Shows the parties in this lobby")
                .executes(call -> showList())
                .build());
        Location here = ctx.hypixel().location();
        if (here != null) onLocation(here);
    }

    @Override
    public void onDisable() {
        snipers.stop();
        cancel(joinTimer);
        cancel(quitTimer);
        cancel(partyTimer);
        cancel(dodgeTimer);
    }

    // ------------------------------------------------------------------ lobby state

    private void onLocation(Location loc) {
        if (loc == handled) return;   // already seen at a chat line (the event comes a tick later)
        handled = loc;
        // A world change after a dodge: it went through, one more in the row.
        if (leaving && !started) {
            // The sound waits for the new world, or loading it cuts the sound off.
            String why = dodgeWhy;
            ctx.scheduler().later(DODGE_SOUND_DELAY, () -> dodgeAlert.alert().text(why).party(null).send());
        }
        if (dodged) {
            long now = System.currentTimeMillis();
            if (now - lastDodgeAt > ROW) dodgeRow = 0;
            if (dodgeRow == 0) rowStartAt = lobbyAt;
            dodgeRow++;
            lastDodgeAt = now;
        }
        reset();
        pregame = loc != null && loc.is("BEDWARS") && loc.inGame();
        teamMode = loc != null ? loc.mode() : null;
    }

    private String teamMode;
    private Location handled;

    private void reset() {
        lobbyAt = System.currentTimeMillis();
        lobbyId++;
        cancel(joinTimer);
        cancel(quitTimer);
        cancel(partyTimer);
        cancel(dodgeTimer);
        dodgeNext = null;
        slowTries = 0;
        partyWait = null;
        mineWaiting = false;
        laterBursts.clear();
        groups.clear();
        joinLines.clear();
        joinBurst.clear();
        quitBurst.clear();
        tabSeen.clear();
        lastTab.clear();
        tabGone.clear();
        entities.clear();
        spawns.clear();
        spawnIds.clear();
        nickJoins.clear();
        partyNicks.clear();
        nickTabs.clear();
        realTab.clear();
        plainJoins.clear();
        pregame = started = dodged = openDodged = leaving = false;
        startAt = 0;
        count = max = before = 0;
        asked = answered = askDone = false;
    }

    /** Who's in tab and in the world, and when each first showed (also run before each chat line). */
    private void scan() {
        if (!pregame || started) return;   // only pregame needs it
        long now = System.currentTimeMillis();
        List<TabEntry> tab;
        prism.api.game.World world;
        try {
            tab = ctx.game().tabList();
            world = ctx.game().world();
        } catch (RuntimeException e) {
            return;
        }
        {
            Set<String> current = new HashSet<>();
            for (TabEntry e : tab) {
                if (e.name() == null) continue;
                String lower = plain(e.name()).toLowerCase(Locale.ROOT);   // pregame names are "§k" + the join line's name
                current.add(lower);
                tabSeen.add(lower);
                // Only your party shows with real names (version 4 UUIDs) in pregame.
                if (e.uuid() != null && e.uuid().version() == 4 && e.name().matches("\\w{1,16}")) realTab.add(lower);
            }
            for (String name : lastTab) if (!current.contains(name)) tabGone.add(new Seen(name, now));
            tabGone.removeIf(g -> now - g.at > 5000);
            lastTab.clear();
            lastTab.addAll(current);
        }
        if (world == null) return;
        for (Player pl : world.players()) {
            if (pl.name() == null) continue;
            int id = pl.entityId();
            if (spawnIds.add(id)) {
                String lower = plain(pl.name()).toLowerCase(Locale.ROOT);
                entities.put(lower, id);
                spawns.add(new Spawn(id, lower, now));
            }
        }
    }

    private void onChat(ChatReceiveEvent e) {
        if (e.type() == ChatReceiveEvent.Type.ACTION_BAR) return;
        String text = e.message().trim();
        if (SLOW.matcher(text).matches()) {
            onSlowDown();
            return;
        }
        if (dodgeNext != null && COOLDOWN.matcher(text).matches()) {
            // Nothing goes until the cooldown is over (a command now would start it again).
            cancel(dodgeTimer);
            Runnable next = dodgeNext;
            dodgeTimer = ctx.scheduler().later(cooldownWait(text), () -> { if (dodgeNext == next) next.run(); });
            return;
        }
        // Hypixel sends your own join line right after the new location, before its event
        Location here = ctx.hypixel().location();
        if (here != null && here != handled) onLocation(here);
        if (readPartyLine(text) || !pregame || started) return;
        scan();
        if (text.equals(START)) {
            onGameStart();
            return;
        }
        Matcher m = COUNTDOWN.matcher(text);
        if (m.matches()) {
            startAt = System.currentTimeMillis() + Long.parseLong(m.group(1)) * 1000;
            return;
        }
        if (text.equals(CANCEL)) {
            startAt = 0;
            return;
        }
        m = JOIN.matcher(text);
        if (m.matches()) {
            count = Integer.parseInt(m.group(2));
            max = Integer.parseInt(m.group(3));
            long now = System.currentTimeMillis();
            if (!asked) askParty();
            joinLines.add(new Join(m.group(1), now));
            // strangers' join lines are scrambled ("§k"); your party's (a nicked teammate's nick too) aren't
            String f = e.formatted() == null ? "" : e.formatted();
            int at = f.indexOf(" has joined");
            if (at > 0 && !f.substring(0, at).contains("\u00A7k")) plainJoins.add(m.group(1).toLowerCase(Locale.ROOT));
            joinBurst.add(m.group(1));
            if (m.group(1).equalsIgnoreCase(myName())) openQueueEarly();
            else snipers.joined();
            cancel(joinTimer);
            joinTimer = ctx.scheduler().later(window(), this::flushJoins);
            return;
        }
        m = QUIT.matcher(text);
        if (m.matches()) {
            count = Math.max(0, count - 1);
            quitBurst.add(System.currentTimeMillis());
            cancel(quitTimer);
            quitTimer = ctx.scheduler().later(Math.max(window(), QUIT_GAP), this::flushQuits);
        }
    }

    // ------------------------------------------------------------------ your party

    /** Your party's size from Hypixel's Mod API (no chat command). */
    private void askParty() {
        asked = true;
        askDone = answered = false;
        askAt = System.currentTimeMillis();
        int lobby = lobbyId;
        ctx.hypixel().party().whenComplete((p, err) -> ctx.scheduler().runOnClientThread(() -> {
            if (lobby != lobbyId) return;
            if (p != null) {
                partyCount = p.inParty() ? p.members().size() : 0;
                answered = true;
            }
            askDone = true;
        }));
    }

    /** Keeps your party up to date from Hypixel's party messages. */
    private boolean readPartyLine(String text) {
        String me = myName().toLowerCase(Locale.ROOT);
        for (Pattern re : PARTY_ADD) {
            Matcher m = re.matcher(text);
            if (m.matches()) {
                if (text.startsWith("You have joined")) party.clear();
                if (!m.group(1).equalsIgnoreCase(me)) party.add(m.group(1).toLowerCase(Locale.ROOT));
                partyCount = -1;
                return true;
            }
        }
        for (Pattern re : PARTY_REMOVE) {
            Matcher m = re.matcher(text);
            if (m.matches()) {
                party.remove(m.group(1).toLowerCase(Locale.ROOT));
                partyCount = -1;
                return true;
            }
        }
        for (Pattern re : PARTY_CLEAR) {
            if (re.matcher(text).matches()) {
                party.clear();
                partyCount = 0;
                return true;
            }
        }
        Matcher m = PARTY_WITH.matcher(text);
        if (m.matches()) {
            for (String n : m.group(1).split("[,●]")) {
                String name = n.replaceAll("\\[[^\\]]+\\]", "").trim();
                if (name.matches("\\w{1,16}") && !name.equalsIgnoreCase(me)) party.add(name.toLowerCase(Locale.ROOT));
            }
            partyCount = -1;
            return true;
        }
        return false;
    }

    /** How many are in your party, you included. */
    int partySize() {
        if (answered && partyCount >= 0) return Math.max(partyCount, 1);   // the Mod API's count, for this lobby
        return Math.max(Math.max(party.size() + 1, partyCount), 1);
    }

    int teamSize() {
        String mode = teamMode == null ? "" : teamMode.toUpperCase(Locale.ROOT);
        if (mode.contains("EIGHT_ONE")) return 1;
        if (mode.contains("EIGHT_TWO")) return 2;
        if (mode.contains("FOUR_THREE")) return 3;
        if (mode.contains("CASTLE")) return 40;
        return 4;
    }

    private String myName() {
        try {
            String n = ctx.game().player() != null ? ctx.game().player().shownName() : null;
            return n == null ? "" : n;
        } catch (RuntimeException e) {
            return "";
        }
    }

    // ------------------------------------------------------------------ parties joining

    private long window() {
        try {
            return Long.parseLong(window.get().replaceAll("\\D", ""));
        } catch (RuntimeException e) {
            return 100;
        }
    }

    private long joinedAt(String name) {
        for (int i = joinLines.size() - 1; i >= 0; i--) if (joinLines.get(i).name.equals(name)) return joinLines.get(i).at;
        return 0;
    }

    private void flushJoins() {
        List<String> names = new ArrayList<>(joinBurst);
        joinBurst.clear();
        if (names.isEmpty() || started) return;
        String me = myName().toLowerCase(Locale.ROOT);
        boolean you = false;
        for (String n : names) if (n.equalsIgnoreCase(me)) you = true;
        if (!you) {
            if (mineWaiting) laterBursts.add(names);
            else addOthers(names, me);
            return;
        }
        // Everyone in the lobby before your own join line never got a join line.
        if (groups.isEmpty()) before = Math.max(0, count - names.size());
        int lobby = lobbyId;
        long waitFor = asked && !askDone ? Math.max(0, 2000 - (System.currentTimeMillis() - askAt)) : 0;
        Runnable done = () -> {
            if (lobby != lobbyId) return;
            mineWaiting = false;
            splitMine(names, me);
            List<List<String>> later = new ArrayList<>(laterBursts);
            laterBursts.clear();
            for (List<String> burst : later) addOthers(burst, me);
        };
        if (waitFor == 0) {
            done.run();
            return;
        }
        mineWaiting = true;
        long since = System.currentTimeMillis();
        Runnable[] poll = new Runnable[1];
        poll[0] = () -> {
            if (lobby != lobbyId) return;
            if (askDone || System.currentTimeMillis() - since >= waitFor) done.run();
            else ctx.scheduler().later(50, poll[0]);
        };
        poll[0].run();
    }

    /** The players already in the lobby have all spawned this long after your join line. */
    private static final long FULL_WAIT = 1500;

    /**
     * Whoever enters the lobby's server gets the next entity id, and a party enters together, so its
     * members' ids follow each other (97% of parties in 123 recorded lobbies). If no run of ids in a
     * row among the players already there is as long as a team, none of them is likely a full party.
     * Solo players who join one after another get ids in a row too, so a long run proves nothing.
     */
    private void fullPartyCheck(int lobby) {
        if (lobby != lobbyId || !fullHere.get() || !pregame || started || leaving) return;
        int team = teamSize();
        prism.api.game.LocalPlayer me = ctx.game().player();
        prism.api.game.World world = ctx.game().world();
        if (team < 2 || team > 4 || me == null || world == null) return;
        int mine = me.entityId();
        List<Integer> ids = new ArrayList<>();
        for (Player pl : world.players()) {
            UUID u = pl.uuid();
            if (pl.entityId() >= mine || (u != null && u.version() == 4)) continue;   // came after you, or your party (real accounts)
            ids.add(pl.entityId());
        }
        if (ids.size() < team) return;
        java.util.Collections.sort(ids);
        int run = 1, longest = 1;
        for (int i = 1; i < ids.size(); i++) {
            run = ids.get(i) - ids.get(i - 1) == 1 ? run + 1 : 1;
            longest = Math.max(longest, run);
        }
        if (longest < team) say("Likely no party of §e" + team + " §7already here");
    }

    /** Your own join burst: your party is whoever's named, then the rest of its size in order. */
    private void splitMine(List<String> names, String me) {
        if (started) return;
        List<String> others = new ArrayList<>(), named = new ArrayList<>(), rest = new ArrayList<>();
        String mine0 = null;
        for (String n : names) {
            if (n.equalsIgnoreCase(me)) mine0 = n;
            else others.add(n);
        }
        for (String n : others) (mate(n) ? named : rest).add(n);
        // Party members already in the lobby got no join line, but show in tab with real names.
        int here = 0;
        for (String n : realTab) {
            boolean inBurst = false;
            for (String x : names) if (x.equalsIgnoreCase(n)) inBurst = true;
            if (!n.equals(me) && !inBurst) here++;
        }
        int more = Math.max(0, partySize() - 1 - named.size() - here);
        List<String> mine = new ArrayList<>();
        mine.add(mine0);
        mine.addAll(named);
        mine.addAll(rest.subList(0, Math.min(more, rest.size())));
        openQueueCheck(Math.max(0, before - Math.max(here, partySize() - 1 - (mine.size() - 1))), false);
        int lobby = lobbyId;
        ctx.scheduler().later(FULL_WAIT, () -> fullPartyCheck(lobby));
        if (!leaving && pregame) ctx.events().post(new PregameEvent(PregameEvent.Kind.READY, null));
        spotNicks(mine, me, true);
        Group g = addGroup(mine, true, null);
        int missing = more - Math.min(more, rest.size());
        if (missing > 0) {
            long until = (joinedAt(mine0) > 0 ? joinedAt(mine0) : System.currentTimeMillis()) + PARTY_WAIT;
            partyWait = new PartyWait(missing, g, until);
            cancel(partyTimer);
            partyTimer = ctx.scheduler().later(Math.max(0, until - System.currentTimeMillis()), this::partyCheck);
        } else if (partySize() > 1) partyHere();
        List<String> strangers = rest.subList(Math.min(more, rest.size()), rest.size());
        if (!strangers.isEmpty()) {
            List<String> s = new ArrayList<>(strangers);
            addGroup(s, false, spotNicks(s, me, false));
        }
    }

    /** A group without you; your party's late members are taken out of it first. */
    private void addOthers(List<String> names, String me) {
        if (started) return;
        List<String> rest = lateMembers(names, me);
        if (!rest.isEmpty()) addGroup(rest, false, spotNicks(rest, me, false));
    }

    private List<String> lateMembers(List<String> names, String me) {
        PartyWait wait = partyWait;
        if (wait == null || wait.missing < 1 || System.currentTimeMillis() > wait.until) return names;
        List<String> named = new ArrayList<>(), unnamed = new ArrayList<>();
        for (String n : names) (mate(n) ? named : unnamed).add(n);
        List<String> take = new ArrayList<>(named.subList(0, Math.min(wait.missing, named.size())));
        int room = wait.missing - take.size();
        if (room > 0 && !unnamed.isEmpty() && unnamed.size() <= room && (!named.isEmpty() || unnamed.size() == 1)) take.addAll(unnamed);
        if (take.isEmpty()) return names;
        wait.missing -= take.size();
        wait.group.names.addAll(take);
        spotNicks(take, me, true);
        if (wait.missing < 1) partyHere();
        List<String> left = new ArrayList<>(names);
        left.removeAll(take);
        return left;
    }

    private void partyHere() {
        cancel(partyTimer);
        partyWait = null;
        splitDodges = 0;
    }

    /** Two seconds after your join line: anyone in your party still missing means it was split. */
    private void partyCheck() {
        PartyWait wait = partyWait;
        partyWait = null;
        if (wait == null || wait.missing < 1 || started || dodged || !split.get() || !dodgeOn.get()) return;
        int size = partySize();
        String what = "Your party didn't all make it in §8(" + (size - wait.missing) + "/" + size + " here)";
        // A nicked member who got here before you has no join line and no real name in tab.
        boolean maybeHere = before >= wait.missing;
        if (maybeHere || timeLeft() < CUTOFF || splitDodges >= SPLIT_DODGES) {
            say(what + " §8(" + (maybeHere ? "they may already be here" : timeLeft() < CUTOFF ? "too close to the start to dodge" : "dodged twice in a row") + ")");
            return;
        }
        splitDodges++;
        dodge(what, "Dodging: our party got split");
    }

    /** A nick's join line has a different scrambled name than its tab entry. */
    private Nicks spotNicks(List<String> names, String me, boolean yours) {
        Set<String> joined = new HashSet<>();
        for (Join j : joinLines) joined.add(j.name.toLowerCase(Locale.ROOT));
        List<String> nicks = new ArrayList<>(), mates = new ArrayList<>();
        for (String n : names) {
            String lower = n.toLowerCase(Locale.ROOT);
            if (lower.equals(me) || tabSeen.contains(lower) || entities.containsKey(lower) || mate(n)) continue;
            long at = joinedAt(n);
            for (Spawn s : spawns) {
                if (!joined.contains(s.name) && s.at >= at - 400 && s.at <= at + 100) {
                    // the player who showed up is one of yours (by real name): a nicked teammate
                    (s.name.equals(me) || mate(s.name) ? mates : nicks).add(lower);
                    nickTabs.put(s.name, lower);
                    break;
                }
            }
        }
        nickJoins.addAll(mates);
        partyNicks.addAll(mates);
        if (nicks.isEmpty()) return null;
        nickJoins.addAll(nicks);
        if (yours) {
            partyNicks.addAll(nicks);   // a nicked teammate isn't announced, nor dodged
            return null;
        }
        if (openDodged) return null;
        String what = (nicks.size() > 1 ? "§e" + nicks.size() + " §7nicks" : "§7A §enick") + " §7joined"
                + (names.size() == 1 ? "" : " with a group of §e" + names.size()) + " " + countText();
        String check = nickDodgeCheck();
        if ("dodge".equals(check)) {
            int total = lobbyNicks();
            dodge(what + (total > nicks.size() ? " §8(" + total + " nicks in the lobby)" : ""),
                    total > nicks.size() ? "Dodging: " + total + " nicks in the lobby" : nicks.size() == 1 ? "Dodging: a nick joined" : "Dodging: " + nicks.size() + " nicks joined");
            return new Nicks(nicks.size(), true, false, what);
        }
        boolean late = "late".equals(check);
        // Came as a party: said on the party's line (see addGroup).
        if (names.size() > 1 && teamSize() > 1) return new Nicks(nicks.size(), false, late, what);
        if (nickAlerts.get()) say(what + (late ? " §8(too close to the start to dodge)" : ""));
        return null;
    }

    /** Someone in your party: named by the Mod API or party messages, or their join line wasn't scrambled. */
    private boolean mate(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return party.contains(lower) || plainJoins.contains(lower);
    }

    private static final class Nicks {
        final int count; final boolean dodged, late; final String what;
        Nicks(int c, boolean d, boolean l, String w) { count = c; dodged = d; late = l; what = w; }
    }

    /** A group bigger than a team holds is more than one party: split where the gaps were widest. */
    private List<List<String>> splitCrowd(List<String> names, int cap) {
        List<List<String>> pieces = new ArrayList<>();
        pieces.add(names);
        for (List<String> p = biggest(pieces, cap); p != null; p = biggest(pieces, cap)) {
            int at = 1;
            long widest = -1;
            for (int i = 1; i < p.size(); i++) {
                long gap = joinedAt(p.get(i)) - joinedAt(p.get(i - 1));
                if (gap > widest) {
                    widest = gap;
                    at = i;
                }
            }
            int idx = pieces.indexOf(p);
            pieces.set(idx, new ArrayList<>(p.subList(0, at)));
            pieces.add(idx + 1, new ArrayList<>(p.subList(at, p.size())));
        }
        return pieces;
    }

    private static List<String> biggest(List<List<String>> pieces, int cap) {
        for (List<String> p : pieces) if (p.size() > cap) return p;
        return null;
    }

    private Group addGroup(List<String> names, boolean you, Nicks nicks) {
        int cap = teamSize();
        boolean crowd = !you && names.size() > 1 && cap > 1 && names.size() > cap;
        List<List<String>> pieces = crowd ? splitCrowd(names, cap) : java.util.Collections.singletonList(names);
        Group first = null;
        for (List<String> piece : pieces) {
            Group g = new Group(piece, you);
            groups.add(g);
            if (first == null) first = g;
        }
        if (nicks != null && nicks.dodged) return first;
        if (openDodged || names.size() < 2 || cap < 2) return first;   // solos: nobody queues as a party

        List<Integer> sizes = new ArrayList<>();
        for (List<String> piece : pieces) sizes.add(piece.size());
        sizes.sort((a, b) -> b - a);
        // Everyone who joined at once counts (a 4+ queue that reads as 3 + 3 is still dodged).
        String check = you ? null : partyDodgeCheck(names.size());
        StringBuilder sizeText = new StringBuilder();
        for (int s : sizes) sizeText.append(sizeText.length() > 0 ? " + " : "").append(s);
        String what = crowd
                ? "§e" + names.size() + " §7joined at once §8(likely " + sizeText + ")"
                : (you ? "Your party" : "Party") + " of §e" + names.size() + " §7joined";
        boolean showNicks = nicks != null && nickAlerts.get();
        String nickNote = showNicks ? " §8· §e" + nicks.count + " §7nick" + (nicks.count == 1 ? "" : "s") : "";
        boolean late = "late".equals(check) || (showNicks && nicks.late);
        if ("dodge".equals(check)) dodge(what + " " + countText() + nickNote, "Dodging: party of " + names.size() + " joined");
        else if (late) say(what + " " + countText() + nickNote + " §8(too close to the start to dodge)");
        else if (joins.get()) say(what + " " + countText() + nickNote);
        else if (showNicks) say(nicks.what);
        return first;
    }

    /**
     * Who left: each quit line takes the nearest tab entry that went within {@link #TAB_GONE} of it
     * (before or after). Quit lines carry a new scrambled name, so the tab is the only way to tell.
     */
    static List<String> leavers(List<Long> quits, List<Seen> gone) {
        List<String> out = new ArrayList<>();
        Set<Seen> taken = new HashSet<>();
        for (long q : quits) {
            Seen best = null;
            for (Seen g : gone) {
                if (taken.contains(g) || Math.abs(g.at - q) > TAB_GONE) continue;
                if (best == null || Math.abs(g.at - q) < Math.abs(best.at - q)) best = g;
            }
            if (best != null) {
                taken.add(best);
                out.add(best.name);
            }
        }
        return out;
    }

    private void flushQuits() {
        List<Long> quits = new ArrayList<>(quitBurst);
        quitBurst.clear();
        if (quits.isEmpty()) return;
        scan();
        List<String> names = new ArrayList<>();
        int nicks = 0;
        for (String tab : leavers(quits, tabGone)) {
            String nick = nickTabs.remove(tab);
            String name = nick != null ? nick : tab;
            if (nick != null && nickJoins.contains(nick) && !partyNicks.contains(nick)) nicks++;
            names.add(name);
        }
        tabGone.removeIf(g -> g.at < quits.get(quits.size() - 1) + TAB_GONE);
        nickJoins.removeAll(names);
        for (Group g : groups) g.names.removeIf(n -> names.contains(n.toLowerCase(Locale.ROOT)));
        groups.removeIf(g -> g.names.isEmpty());
        if (started) return;
        boolean party = quits.size() > 1 && teamSize() > 1 && leaves.get();
        boolean showNicks = nicks > 0 && nickLeaves.get();
        String nickText = nicks == 1 ? "§7A §enick" : "§e" + nicks + " §7nicks";
        if (party) say("Party of §e" + quits.size() + " §7left " + countText() + (showNicks ? " §8· §e" + nicks + " §7nick" + (nicks == 1 ? "" : "s") : ""));
        else if (showNicks) say(nickText + " §7left " + countText());
    }

    private String countText() {
        return max > 0 ? "§8(" + count + "/" + max + ")" : "";
    }

    // ------------------------------------------------------------------ Auto Dodge

    private boolean dodgeOn() {
        return dodgeOn.get();
    }

    private long timeLeft() {
        return startAt > 0 ? startAt - System.currentTimeMillis() : Long.MAX_VALUE;
    }

    private static int min(String choice) {
        String digits = choice == null ? "" : choice.replaceAll("\\D", "");
        return digits.isEmpty() ? 0 : Integer.parseInt(digits);
    }

    /** "dodge", "late" (too close to the start) or null. */
    private String partyDodgeCheck(int size) {
        int min = partyOn.get() ? min(partyDodge.get()) : 0;
        if (dodged || started || !dodgeOn() || min == 0 || Math.min(size, 4) < min) return null;
        return timeLeft() < CUTOFF ? "late" : "dodge";
    }

    private int openMin() {
        return openOn.get() ? min(openDodge.get()) : 0;
    }

    private int lobbyNicks() {
        int n = 0;
        for (String nick : nickJoins) if (!partyNicks.contains(nick)) n++;
        return n;
    }

    private String nickDodgeCheck() {
        int min = nickOn.get() ? min(nickDodge.get()) : 0;
        if (dodged || started || !dodgeOn() || min == 0 || lobbyNicks() < min) return null;
        return timeLeft() < CUTOFF ? "late" : "dodge";
    }

    /** At your own join line: the lobby is already open past the setting even if all the others were your party. */
    private void openQueueEarly() {
        if (dodged || started || !groups.isEmpty() || !dodgeOn() || openMin() == 0) return;
        if (!askDone && partyCount < 0) return;   // party unknown: splitMine checks once the Mod API answers
        boolean known = askDone || partyCount >= 0;
        int mates = Math.max(0, (known ? partySize() : Math.max(partySize(), teamSize())) - 1);
        int strangers = count - 1 - mates;
        if (strangers >= openMin()) openQueueCheck(strangers, mates > 0);
    }

    /** You joined a lobby that already had this many players (not counting your party). */
    private void openQueueCheck(int waiting, boolean atLeast) {
        int min = openMin();
        if (dodged || started || waiting < 1 || !dodgeOn() || min == 0 || waiting < min) return;
        String what = "§e" + waiting + (atLeast ? "+" : "") + " §7already in the lobby " + countText();
        if (timeLeft() < CUTOFF) {
            say(what + " §8(too close to the start to dodge)");
            return;
        }
        openDodged = true;   // no more lobby lines: you're leaving
        dodge(what, "Dodging: " + waiting + (atLeast ? "+" : "") + " already in the lobby");
    }

    /** Tags worth leaving for: snipers, cheaters, boosters (not Replays Needed, Caution, Annoying...). */
    private static final Set<String> SERIOUS = new HashSet<>(java.util.Arrays.asList("Sniper", "Possible Sniper", "Legit Sniper",
            "Confirmed Cheater", "Blatant Cheater", "Closet Cheater", "Cheater", "Hacker", "Hacker or Sniper", "Booster", "Botting"));

    /** Blacklist Tags found someone (in pregame: someone who talked). */
    private void onTagged(prism.api.tags.PlayerTaggedEvent e) {
        if (!pregame || started || dodged || leaving || !dodgeOn() || !tagOn.get()) return;
        if (mate(e.name())) return;
        List<String> bad = new ArrayList<>();
        for (String t : e.tags()) if (SERIOUS.contains(t) && !bad.contains(t)) bad.add(t);
        if (bad.isEmpty()) return;
        String what = ctx.game().name(e.name()) + " §7is tagged §c" + String.join("§7, §c", bad);
        if (timeLeft() < CUTOFF) {
            say(what + " §8(too close to the start to dodge)");
            return;
        }
        dodge(what, "Dodging: " + e.name() + " is tagged " + String.join(", ", bad));
    }

    private void dodge(String what, String partyNotice) {
        dodged = true;
        say("§cDodging" + Style.SEP + what);
        leaving = true;
        dodgeWhy = prism.api.game.Text.plain(what).trim();
        ctx.events().post(new PregameEvent(PregameEvent.Kind.DODGED, prism.api.game.Text.plain(what)));
        if (pcDodges.get() && partySize() > 1) {
            // After the dodge command (two at once can get Hypixel's slow down).
            ctx.scheduler().later(500, () -> { if (dodgeOn() && System.currentTimeMillis() >= slowUntil) ctx.game().sendChat("/pc " + partyNotice); });
        }
        sendDodge(1);
    }

    /** Auto Dodge turned off: drops a dodge still waiting to go out or be retried. */
    private void stopDodge() {
        cancel(dodgeTimer);
        dodgeNext = null;
    }

    private String dodgeCommand() {
        return "/limbo".equals(command.get()) ? "/limbo" : "/l";
    }

    /** The dodge command, checked: no world change within 2 s and it goes again, up to 3 tries. */
    private void sendDodge(int tries) {
        if (started || !dodgeOn()) return;
        cancel(dodgeTimer);
        long wait = slowUntil - System.currentTimeMillis();
        if (wait > 0) {
            dodgeNext = null;
            dodgeTimer = ctx.scheduler().later(wait, () -> {
                if (started || !dodgeOn()) return;
                if (timeLeft() < CUTOFF) say("§cDodge didn't go through §8· too close to the start");
                else sendDodge(tries);
            });
            return;
        }
        // Map list: Map Queue's /req leaves the lobby itself (/l bedwars first); a retry, or no Map Queue, uses /l
        Location here = ctx.hypixel().location();
        boolean queued = tries == 1 && Requeue.MAP_LIST.equals(command.get()) && here != null && Requeue.queueMapList(ctx, here.mode(), here.map());
        if (!queued) ctx.game().sendChat(dodgeCommand());
        dodgeTry = tries;
        int lobby = lobbyId;
        dodgeNext = () -> {
            dodgeNext = null;
            if (started || lobby != lobbyId || !dodgeOn()) return;
            if (tries >= DODGE_TRIES) {
                say("§cDodge didn't go through after " + DODGE_TRIES + " tries");
                return;
            }
            if (timeLeft() < CUTOFF) {
                say("§cDodge didn't go through §8(too close to the start to try again)");
                return;
            }
            say("§cDodge didn't go through, trying again §8(" + (tries + 1) + "/" + DODGE_TRIES + ")");
            sendDodge(tries + 1);
        };
        Runnable next = dodgeNext;
        dodgeTimer = ctx.scheduler().later(tries == 1 ? DODGE_CHECK : DODGE_RETRY, () -> { if (dodgeNext == next) next.run(); });
    }

    /** Hypixel's "Woah there, slow down!": the refused dodge goes again once the limit is over. */
    private void onSlowDown() {
        slowUntil = System.currentTimeMillis() + SLOW_WAIT;
        if (dodgeNext == null || started || !dodgeOn()) return;
        int tries = dodgeTry;
        dodgeNext = null;
        cancel(dodgeTimer);
        if (++slowTries > SLOW_TRIES) {
            say("§cDodge didn't go through §8· Hypixel said slow down");
            return;
        }
        say("§cHypixel says slow down, dodging again in " + SLOW_WAIT / 1000 + "s");
        sendDodge(tries);
    }

    private static long cooldownWait(String text) {
        Matcher m = COOLDOWN_SECS.matcher(text);
        long ms = m.find() ? (long) (Double.parseDouble(m.group(1)) * 1000) : text.toLowerCase(Locale.ROOT).contains("about a second") ? 1000 : 1500;
        return ms + 500;
    }

    // ------------------------------------------------------------------ the game starts

    private void onGameStart() {
        cancel(joinTimer);
        cancel(quitTimer);
        flushJoins();
        flushQuits();
        started = true;
        sayDodgeRow();
    }

    /** "Found a game after 3 dodges (2m 14s)" in party chat. */
    private void sayDodgeRow() {
        long now = System.currentTimeMillis();
        int n = now - lastDodgeAt <= ROW ? dodgeRow : 0;
        dodgeRow = 0;
        if (n == 0 || !pcCount.get() || partySize() < 2 || now < slowUntil) return;
        long secs = Math.max(0, (now - rowStartAt) / 1000);
        String took = secs >= 60 ? secs / 60 + "m " + secs % 60 + "s" : secs + "s";
        ctx.game().sendChat("/pc Found a game after " + n + " dodge" + (n == 1 ? "" : "s") + " (" + took + ")");
    }

    /** A nick's entity is the one no join line names that showed just before its join line. */
    private Map<String, Integer> pairedByTime() {
        Set<String> named = new HashSet<>();
        for (Join j : joinLines) named.add(j.name.toLowerCase(Locale.ROOT));
        Map<String, Integer> paired = new LinkedHashMap<>();
        Set<Spawn> claimed = new HashSet<>();
        String me = myName().toLowerCase(Locale.ROOT);
        for (Join j : joinLines) {
            String lower = j.name.toLowerCase(Locale.ROOT);
            if (lower.equals(me) || entities.containsKey(lower)) continue;
            for (Spawn s : spawns) {
                if (!claimed.contains(s) && !named.contains(s.name) && s.at >= j.at - 400 && s.at <= j.at + 100) {
                    claimed.add(s);
                    paired.put(j.name, s.id);
                    break;
                }
            }
        }
        return paired;
    }

    private void showList() {
        if (pregame && !started && !groups.isEmpty()) {
            List<String> sizes = new ArrayList<>();
            int you = 0;
            for (Group g : groups) {
                if (g.you) you = g.names.size();
                else if (g.names.size() > 1) sizes.add(String.valueOf(g.names.size()));
            }
            say(sizes.isEmpty() ? "No parties yet" : "§e" + sizes.size() + " §7" + (sizes.size() == 1 ? "party" : "parties")
                    + " §8(" + String.join(", ", sizes) + ")" + (you > 1 ? " §7+ your party of §e" + you : "") + " " + countText());
            return;
        }
        say("Not in a Bed Wars lobby");
    }

    private static String plain(String s) { return s.replaceAll("\u00A7.", ""); }

    private void say(String text) {
        ctx.game().say(text);
    }

    private static void cancel(Scheduler.Task t) {
        if (t != null) t.cancel();
    }
}
