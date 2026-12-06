package prism.builtin.lobby;

import java.util.Collections;
import java.util.UUID;

/** Checks the sniper list's scheduling, hidden-status rule and pregame matching. Run by `gradle check`. */
public final class SnipersSelfTest {
    private static int failed;

    public static void main(String[] args) {
        long t = 1_000_000_000L;
        Finder f = new Finder();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();

        // new players are checked first; one seen in your game who shows offline hides their status
        check(f.add(a, "Alpha", "Sniper", t, true), "new player");
        check(!f.add(a, "Alpha", null, t, true), "same player again isn't new");
        check(f.next(t, Collections.<UUID>emptySet()) == f.get(a), "new player due at once");
        f.status(f.get(a), false, null, null, null, t + 10_000);
        check(f.get(a).state == Finder.State.HIDDEN, "offline right after your game = hidden");
        check(Finder.due(f.get(a)) == Long.MAX_VALUE, "hidden never checked");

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
        check(f.candidates(t + 1000).size() == 1, "one candidate");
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
        check(Finder.due(f.get(b)) >= later + 30_000, "failed check waits");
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
        java.util.List<Finder.Entry> cand = q.candidates(t + 3_000);
        check(cand.size() == 2 && cand.get(0).id.equals(m2) && cand.get(1).id.equals(m1), "online candidates, Bed Wars first");
        check(q.candidates(t + Finder.RECENT + 5_000).isEmpty(), "not seen lately: not a candidate");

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
