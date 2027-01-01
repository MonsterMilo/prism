package prism.builtin.lobby;

import java.util.Collections;
import java.util.UUID;

/** Checks the sniper list's scheduling, hidden-status rule and pregame matching. Run by `gradle check`. */
public final class SnipersSelfTest {
    private static int failed;

    public static void main(String[] args) {
        long t = 1_000_000_000L;
        Finder.zone = java.time.ZoneOffset.UTC;
        Finder f = new Finder();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();

        // new players are checked first; one seen in your game who shows offline hides their status
        check(f.add(a, "Alpha", "Sniper", t, true), "new player");
        check(!f.add(a, "Alpha", null, t, true), "same player again isn't new");
        check(f.next(t, Collections.<UUID>emptySet()) == f.get(a), "new player due at once");
        f.status(f.get(a), false, null, null, null, t + 10_000);
        check(f.get(a).state == Finder.State.HIDDEN, "offline right after your game = hidden");
        check(Finder.due(f.get(a), t) == Long.MAX_VALUE, "hidden never checked");

        // an offline player added by hand is just offline, and comes back after 20 minutes
        f.add(b, "Bravo", "Added", t, false);
        f.status(f.get(b), false, null, null, null, t);
        check(f.get(b).state == Finder.State.OFFLINE, "offline");
        check(f.next(t + 60_000, Collections.<UUID>emptySet()) == null, "offline not due yet");
        check(f.next(t + Finder.OFFLINE_EVERY, Collections.<UUID>emptySet()) == f.get(b), "offline due after 20 min");

        // Bed Wars players come before offline ones, and are pregame candidates
        f.add(c, "Charlie", "Cheater", t, false);
        f.status(f.get(c), true, "BEDWARS", "BEDWARS_EIGHT_TWO", "Lighthouse", t);
        check(f.get(c).state == Finder.State.BEDWARS, "in Bed Wars");
        long later = t + Finder.OFFLINE_EVERY + Finder.BEDWARS_EVERY;
        check(f.next(later, Collections.<UUID>emptySet()) == f.get(c), "Bed Wars before offline");
        check(f.candidates(t + 1000, "BEDWARS_EIGHT_TWO").size() == 1, "one candidate");
        check(f.next(t + 1000, Collections.singleton(c)) == f.get(c), "urgent first");

        // one you added this session goes before the rest whenever due, even an offline one before Bed Wars
        f.get(b).priority = true;
        check(f.next(later, Collections.<UUID>emptySet()) == f.get(b), "added this session first");
        check(f.next(t + 60_000 + Finder.BEDWARS_EVERY, Collections.<UUID>emptySet()) == f.get(c), "not due: the rest go on");
        check(f.next(later, Collections.singleton(c)) == f.get(c), "urgent still before it");
        f.get(b).priority = false;

        // matching: same mode and map, and not there long before you joined
        long you = t + 30_000;
        check(Finder.inYourGame(f.get(c), "BEDWARS_EIGHT_TWO", "lighthouse", you), "same mode + map");
        check(!Finder.inYourGame(f.get(c), "BEDWARS_FOUR_FOUR", "Lighthouse", you), "other mode");
        check(!Finder.inYourGame(f.get(c), "BEDWARS_EIGHT_TWO", "Aquarium", you), "other map");
        check(!Finder.inYourGame(f.get(c), "BEDWARS_EIGHT_TWO", "Lighthouse", t + Finder.BEFORE_YOU + 60_000), "there long before you");
        f.status(f.get(c), true, "BEDWARS", "BEDWARS_EIGHT_TWO", "Lighthouse", t + 600_000);
        check(f.get(c).whereSince == t, "staying put keeps the time they got there");
        f.status(f.get(c), true, "BEDWARS", "BEDWARS_EIGHT_TWO", "Aquarium", t + 700_000);
        check(f.get(c).whereSince == t + 700_000, "a new map resets it");

        // failures wait; saving and loading keeps everything
        f.failed(f.get(b), later, 30_000);
        check(Finder.due(f.get(b), later) >= later + 30_000, "failed check waits");
        Finder g = new Finder();
        g.load(prism.api.json.Json.parse(prism.api.json.Json.write(f.save())));
        check(g.size() == 3 && g.get(c).map.equals("Aquarium") && g.get(a).state == Finder.State.HIDDEN, "save + load");

        // forgotten after 30 days without being seen online
        check(g.prune(t + Finder.FORGET + 650_000) == 2, "prune offline ones");
        check(Finder.mode("BEDWARS_FOUR_THREE").equals("Threes"), "mode name");
        // pregame candidates: online anywhere recently counts too, Bed Wars ones first
        Finder q = new Finder();
        UUID m1 = UUID.randomUUID(), m2 = UUID.randomUUID(), m3 = UUID.randomUUID();
        q.add(m1, "Lobbyist", "Sniper", t, false);
        q.status(q.get(m1), true, "MAIN", "LOBBY", null, t + 2_000);
        q.add(m2, "Bedder", "Sniper", t, false);
        q.status(q.get(m2), true, "BEDWARS", "LOBBY", null, t + 1_000);
        q.add(m3, "Gone", "Sniper", t, false);
        q.status(q.get(m3), false, null, null, null, t);
        java.util.List<Finder.Entry> cand = q.candidates(t + 3_000, "BEDWARS_EIGHT_TWO");
        check(cand.size() == 2 && cand.get(0).id.equals(m2) && cand.get(1).id.equals(m1), "online candidates, Bed Wars first");
        check(q.candidates(t + Finder.RECENT + 5_000, "BEDWARS_EIGHT_TWO").isEmpty(), "not seen lately: not a candidate");

        // the shared Urchin list: new snipers on, taken-back tags off (not ones you added), unknown removals ignored
        Finder u = new Finder();
        UUID x = UUID.randomUUID(), y = UUID.randomUUID(), z = UUID.randomUUID();
        check(u.urchin(x, "Xray", java.util.Arrays.asList("Sniper"), true, t), "urchin adds");
        check(u.get(x).why.equals("Urchin: Sniper") && u.get(x).state == Finder.State.NEW, "urchin reason, checked first");
        check(!u.urchin(z, null, Collections.<String>emptyList(), false, t), "removal for someone unlisted: nothing");
        check(u.urchin(x, null, Collections.<String>emptyList(), false, t) && u.get(x) == null, "removal takes them off");
        u.add(y, "Yank", "Added", t, false);
        u.get(y).manual = true;
        check(!u.urchin(y, null, Collections.<String>emptyList(), false, t) && u.get(y) != null, "added by hand stays");
        u.urchin(x, "Xray", java.util.Arrays.asList("Sniper"), true, t);
        u.add(z, "Zulu", "Sniper", t, true);
        check(u.clearOwn() == 2 && u.get(x) != null && u.get(y) == null && u.get(z) == null, "clear keeps Urchin's, takes yours");
        u.add(y, "Yank", "Added", t, false);
        u.get(y).manual = true;
        Finder u2 = new Finder();
        u2.load(u.save());
        check(u2.get(y).manual, "manual saved");
        check(Finder.tagName("possible_sniper").equals("Possible Sniper"), "tag name");
        check(Finder.tagName("LEGIT SNIPER").equals("Legit Sniper"), "tag name caps");

        // back-off: offline checks in a row slow a player down; being seen online resets it
        Finder k = new Finder();
        UUID k1 = UUID.randomUUID();
        k.add(k1, "Quiet", "Sniper", t, false);
        Finder.Entry ke = k.get(k1);
        long at = t;
        for (int i = 0; i < Finder.SLOW_AFTER; i++) k.status(ke, false, null, null, null, at += Finder.OFFLINE_EVERY);
        check(ke.misses == Finder.SLOW_AFTER && Finder.offlineEvery(ke, at) == Finder.SLOW_EVERY, "slows down after misses");
        ke.misses = Finder.RARE_AFTER;
        check(Finder.offlineEvery(ke, at) == Finder.RARE_EVERY, "rare after many misses");
        check(Finder.due(ke, at) == at + Finder.RARE_EVERY, "due follows back-off");
        k.status(ke, true, "BEDWARS", "BEDWARS_FOUR_FOUR", "Lotus", at);
        check(ke.misses == 0 && ke.modes.get("BEDWARS_FOUR_FOUR") == 1, "online resets misses, counts the mode");
        k.status(ke, false, null, null, null, at + 60_000);
        check(Finder.offlineEvery(ke, at + 60_000) == Finder.ACTIVE_EVERY, "seen today: checked often");

        // usual hours: two sittings at an hour make it usual; then twice as often, and a pregame candidate
        Finder hb = new Finder();
        UUID h1 = UUID.randomUUID();
        long day = 24 * 60 * 60_000L, base = 20L * day + 20 * 60 * 60_000L;   // 20:00 UTC
        hb.add(h1, "Habit", "Sniper", base - 3 * day, false);
        Finder.Entry he = hb.get(h1);
        hb.status(he, true, "BEDWARS", "BEDWARS_EIGHT_TWO", "Lotus", base - 2 * day);
        hb.status(he, true, "BEDWARS", "BEDWARS_EIGHT_TWO", "Lotus", base - 2 * day + 60_000);   // same sitting
        check(he.hours[20] == 1, "one sitting counted once");
        hb.status(he, true, "BEDWARS", "BEDWARS_EIGHT_TWO", "Lotus", base - day);
        check(he.hours[20] == 2 && Finder.usualHour(he, base), "usual hour");
        hb.status(he, false, null, null, null, base - day + 60_000);
        for (int i = 0; i < Finder.SLOW_AFTER; i++) hb.status(he, false, null, null, null, base - day + 120_000 + i);
        check(Finder.offlineEvery(he, base) == Finder.SLOW_EVERY / 2, "usual hour halves the wait");
        check(Finder.offlineEvery(he, base + 6 * 60 * 60_000L) == Finder.SLOW_EVERY, "other hours don't");
        check(hb.candidates(base, "BEDWARS_EIGHT_TWO").size() == 1, "usual player in their mode: a pregame candidate");
        check(hb.candidates(base, "BEDWARS_FOUR_FOUR").isEmpty(), "not their mode: not a candidate");
        Finder hb2 = new Finder();
        hb2.load(hb.save());
        check(hb2.get(h1).hours[20] == 2 && hb2.get(h1).misses == he.misses && hb2.get(h1).modes.containsKey("BEDWARS_EIGHT_TWO"), "habits saved");

        // a list saved before misses existed: long-offline players start slowed down
        java.util.Map<String, Object> old = new java.util.LinkedHashMap<>(hb.save().get(0));
        old.remove("misses");
        old.put("online", 0L);
        old.put("state", "OFFLINE");
        old.put("added", 0L);
        old.put("checked", 2 * day);
        Finder hb3 = new Finder();
        hb3.load(Collections.singletonList(old));
        check(hb3.get(h1).misses == Finder.SLOW_AFTER, "old saves start slowed down");

        // lobby sightings: in Bed Wars right now, even when they hide their status
        Finder ls = new Finder();
        UUID l1 = UUID.randomUUID();
        ls.add(l1, "Hider", "Sniper", t, true);
        ls.status(ls.get(l1), false, null, null, null, t + 1_000);
        check(ls.get(l1).state == Finder.State.HIDDEN, "hidden first");
        check(ls.sighted(ls.get(l1), "Hider2", t + 5_000), "lobby sighting is news");
        check(!ls.sighted(ls.get(l1), null, t + 15_000), "still there: not news");
        check(ls.get(l1).state == Finder.State.BEDWARS && "LOBBY".equals(ls.get(l1).mode) && ls.get(l1).name.equals("Hider2"), "in a Bed Wars lobby, name updated");
        check(ls.candidates(t + 20_000, "BEDWARS_EIGHT_ONE").size() == 1, "lobby sighting: a pregame candidate");
        check(!Finder.inYourGame(ls.get(l1), "BEDWARS_EIGHT_ONE", "Lotus", t + 20_000), "a lobby isn't your game");

        // the lobby feed: a sniper who just left a lobby is checked first, a moment later
        Finder lf = new Finder();
        UUID f1 = UUID.randomUUID(), f2 = UUID.randomUUID();
        lf.add(f1, "Leaver", "Sniper", t, false);
        lf.add(f2, "Other", "Sniper", t, false);
        lf.status(lf.get(f1), false, null, null, null, t);
        check(!lf.inLobby(lf.get(f1), null, true, t - 1_000), "older than the last check: ignored");
        check(lf.get(f1).state == Finder.State.OFFLINE, "and changes nothing");
        check(lf.inLobby(lf.get(f1), null, false, t + 10_000), "joined a lobby");
        check(lf.get(f1).state == Finder.State.BEDWARS && lf.get(f1).name.equals("Leaver") && lf.get(f1).misses == 0, "online in Bed Wars, name kept");
        check(lf.inLobby(lf.get(f1), null, true, t + 20_000), "left it");
        java.util.List<UUID> firstUp = java.util.Arrays.asList(f1, f2);
        check(lf.next(t + 20_500, firstUp) == lf.get(f2), "not checked before the new place shows");
        check(lf.next(t + 20_000 + Finder.LEFT_WAIT, firstUp) == lf.get(f1), "then first");
        lf.status(lf.get(f1), true, "BEDWARS", "BEDWARS_EIGHT_TWO", "Lotus", t + 22_500);
        check(Finder.inYourGame(lf.get(f1), "BEDWARS_EIGHT_TWO", "Lotus", t + 15_000), "in your game");

        // seen in a lobby: "offline" only means a hidden status, until they leave or aren't seen for a while
        Finder hl = new Finder();
        UUID g1 = UUID.randomUUID();
        hl.add(g1, "Hides", "Sniper", t, false);
        hl.inLobby(hl.get(g1), null, false, t + 1_000);
        hl.status(hl.get(g1), false, null, null, null, t + 5_000);
        check(hl.get(g1).state == Finder.State.BEDWARS && hl.get(g1).misses == 0, "still in the lobby");
        hl.status(hl.get(g1), false, null, null, null, t + 1_000 + Finder.IN_LOBBY);
        check(hl.get(g1).state == Finder.State.OFFLINE, "not seen for a while: offline");
        hl.inLobby(hl.get(g1), null, false, t + 300_000);
        hl.inLobby(hl.get(g1), null, true, t + 301_000);
        hl.status(hl.get(g1), false, null, null, null, t + 303_000);
        check(hl.get(g1).state == Finder.State.OFFLINE, "left the lobby: offline counts");

        // the shared Aurora list: beside Urchin's, each only takes off what the other doesn't back
        Finder au = new Finder();
        UUID a1 = UUID.randomUUID(), a2 = UUID.randomUUID(), a3 = UUID.randomUUID();
        java.util.List<String> sn = Collections.singletonList("Sniper"), none = Collections.<String>emptyList();
        au.aurora(a1, "OnlyAurora", sn, true, t);
        au.urchin(a2, "Both", sn, true, t);
        au.aurora(a2, "Both", sn, true, t);
        au.add(a3, "Mine", "Added", t, false);
        check("Aurora: Sniper".equals(au.get(a1).why) && "Urchin: Sniper".equals(au.get(a2).why), "who tagged them");
        check(au.clearOwn() == 1 && au.size() == 2, "clear leaves both shared lists");
        Finder au2 = new Finder();
        au2.load(au.save());
        check(au2.get(a2).aurora, "saved");
        au.urchin(a2, null, none, false, t);
        check(au.get(a2) != null && "Aurora: Sniper".equals(au.get(a2).why), "Urchin took it back, Aurora didn't");
        au.aurora(a1, null, none, false, t);
        au2.aurora(a2, null, none, false, t);
        check(au.get(a1) == null && au2.get(a2) != null, "Aurora took it back, Urchin didn't");
        check(!au.aurora(a3, null, none, false, t), "not listed: nothing");
        au.aurora(a3, "AuroraFirst", sn, true, t);
        au.urchin(a3, "AuroraFirst", sn, true, t);
        au.aurora(a3, null, none, false, t);
        check(au.get(a3) != null && "Urchin: Sniper".equals(au.get(a3).why), "Aurora first, then Urchin: stays");

        // met in your game: still the shared list's, so it can take them off and clear leaves them
        Finder met = new Finder();
        met.aurora(a1, "Aurora", sn, true, t);
        met.urchin(a2, "Urchin", sn, true, t);
        check(!met.met(a1, "Aurora", "Sniper", t) && !met.met(a2, "Urchin", "Sniper", t) && met.met(a3, "New", "Sniper", t), "only the new one is new");
        check("Sniper".equals(met.get(a3).why) && met.get(a1).inGameAt == t, "met: their tags, seen in your game");
        check(met.clearOwn() == 1 && met.size() == 2, "clear leaves the shared ones you met");
        met.aurora(a1, null, none, false, t);
        met.urchin(a2, null, none, false, t);
        check(met.size() == 0, "the lists take them off after you met them");

        // cheaters who left a lobby: one check each, the latest first, never an old leave or one who came back
        Cheaters ch = new Cheaters();
        ch.left(a1, "Old", "Closet Cheater", t - Finder.BEFORE_YOU - 1);
        ch.left(a2, "First", "Blatant Cheater", t - 10_000);
        ch.left(a3, "Second", "Confirmed Cheater", t - 5_000);
        UUID a4 = UUID.randomUUID(), a5 = UUID.randomUUID();
        ch.left(a4, "JustNow", "Closet Cheater", t);
        ch.left(a5, "Back", "Closet Cheater", t - 3_000);
        ch.back(a5);
        Finder.Entry c1 = ch.next(t), c2 = ch.next(t);
        check(c1.id.equals(a3) && c2.id.equals(a2) && ch.next(t) == null, "latest first, once each");
        check(ch.next(t + Finder.LEFT_WAIT).id.equals(a4), "2 s after they left");
        check("Confirmed Cheater".equals(c1.cheat), "their tag");
        ch.failed(c1, t, 30_000);   // no answer: once more, while they can still be in your pregame
        check(ch.next(t + 29_000) == null && ch.next(t + 30_000) == c1, "a failed check is tried again");
        ch.failed(c1, t + Finder.BEFORE_YOU, 30_000);
        check(ch.next(t + Finder.BEFORE_YOU + 30_000) == null, "not once they're too old");
        new Finder().status(c1, true, "BEDWARS", "EIGHT_TWO", "Lectus", t);
        check(Finder.inYourGame(c1, "EIGHT_TWO", "Lectus", t - 60_000), "in your game");

        // regular party mates: 3 games in 14 days
        Finder pm = new Finder();
        UUID p1 = UUID.randomUUID();
        pm.partyGame(Collections.singleton(p1), t);
        pm.partyGame(Collections.singleton(p1), t + 1_000);
        check(!pm.regular(p1, t + 2_000), "two games: not yet");
        pm.partyGame(Collections.singleton(p1), t + 2_000);
        check(pm.regular(p1, t + 3_000), "three games: a regular");
        check(!pm.regular(p1, t + Finder.MATE_DAYS + 1_000), "forgotten after 14 days");
        Finder pm2 = new Finder();
        pm2.loadMates(prism.api.json.Json.parse(prism.api.json.Json.write(pm.saveMates())), t + 3_000);
        check(pm2.regular(p1, t + 3_000), "mates saved");

        if (failed > 0) {
            System.out.println(failed + " sniper finder checks failed");
            System.exit(1);
        }
        System.out.println("sniper finder: all checks passed");
    }

    private static void check(boolean ok, String what) {
        if (!ok) {
            failed++;
            System.out.println("FAILED: " + what);
        }
    }
}
