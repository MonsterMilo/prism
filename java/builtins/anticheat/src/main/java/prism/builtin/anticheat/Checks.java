package prism.builtin.anticheat;

import java.util.LinkedHashMap;
import java.util.Map;

/** The checks, in menu order: label, what the menu says, what the hover says, and when it flags. */
final class Checks {
    private Checks() {}

    static final class Check {
        final String id, key, label, menu, about;
        final double limit;

        Check(String id, String label, String menu, String about, double limit) {
            this.id = id;
            this.key = id.toLowerCase();
            this.label = label;
            this.menu = menu;
            this.about = about;
            this.limit = limit;
        }
    }

    static final Map<String, Check> ALL = new LinkedHashMap<>();

    private static void add(String id, String label, String menu, String about, double limit) {
        ALL.put(id, new Check(id, label, menu, about, limit));
    }

    static {
        Cfg c = new Cfg();
        add("Eagle", "Eagle", "Crouching for 1-3 ticks at every block while bridging",
                "Legit scaffold / eagle: crouching for 1-3 ticks at every block while bridging. Falling off a bridge into the void counts against it.", c.eagleVL);
        add("Scaffold", "Scaffold", "Keep-Y, fast backwards bridging, impossible aim or safewalk",
                "Keep-Y and scaffold: placing mid-air at one height while jumping, bridging backwards too fast, a block every tick, placing where they couldn't have aimed, or safewalk (fast straight bridging with no crouch and a locked head).", c.keepYVL);
        add("FastMine", "FastMine", "Breaking blocks faster than possible",
                "Breaking blocks (beds too) before the break could have finished.", c.fastMineVL);
        add("AutoTool", "Auto Tool", "The right tool in hand the tick mining starts",
                "Auto tool: the right tool comes into their hand on the same tick they start mining, block after block.", c.autoToolVL);
        add("BreakDelay", "No Break Delay", "Starting the next block right after a break",
                "No break delay: starting the next block right after a break (the game waits 6 ticks).", c.breakDelayVL);
        add("Timer", "Timer", "Frozen in mid-air, then carrying on from the same spot",
                "Timer: frozen in mid-air with no movement or head turns at all (usually right after being knocked off), then carrying on from the same spot. Invisibility potions too.", c.freezeVL);
        add("Stasis", "Stasis", "Hanging still in mid-air while turning or placing",
                "Stasis: hanging still in mid-air with nothing below them while still turning their head, placing blocks, swinging or throwing a pearl. Invisibility potions too.", c.stasisVL + 1);
        add("Displace", "KB Displace", "Head turning away at a hit to aim the knockback",
                "Knockback displacement: their head turns sideways (or right round, 180°, with a knockback stick) for a moment at a hit and straight back, so you fly where it pointed.", c.displaceVL);
        add("KillAura", "Kill Aura", "Head snapping between players in reach while hitting",
                "Kill aura: while hitting, the head snaps straight from one player in reach to another, again and again, landing dead on each.", c.auraVL);
        add("AntiFireball", "Anti Fireball", "Head snapping onto a fireball to hit it back",
                "Anti fireball: the head snaps onto a fireball flying at them and hits it back in the same moment.", c.fbVL);
        add("AutoBlock", "AutoBlock", "Sword unblocked for just one tick at each hit",
                "Partial (Raven) and Legit (Myau) autoblock: the sword unblocked for just one tick at each hit.", c.abVL);
        add("BlockHit", "Auto Block-Hit", "Blocking right after nearly every hit, same timing",
                "Auto block-hit: blocking with the sword right after nearly every hit, at the same moment each time. By hand people skip some.", c.blockHitVL);
        add("AutoDefend", "Auto Defend", "Covering a bed faster than by hand",
                "Auto bed defense: covering a bed faster than by hand, or in the exact order Myau's module places it.", c.defendVL);
        add("AutoClutch", "Auto Clutch", "Catching a fall with a head snap and fast blocks",
                "Auto clutch: after being knocked off, catching the fall with a head snap and blocks placed every tick, and landing on them; or blocks kept under their feet in mid-air while being hit again and again. Bridging up or out with jumps, or spamming blocks that don't save them, never counts.", c.clutchVL);
        add("AutoBlockIn", "Auto Block-In", "Walls around themselves faster than by hand",
                "Auto block-in: walls around themselves placed faster than by hand (5+ blocks round the body in 0.3 s, or one per tick turning between ticks).", c.blockInVL);
        add("JumpReset", "Jump Reset", "Jumping the exact tick knockback lands, nearly every hit",
                "Jump reset (velocity): jumping on the exact tick the knockback lands on 80%+ of the hits they take on the ground (6+ hits). By hand people manage about half.", c.jumpResetVL);
    }
}
