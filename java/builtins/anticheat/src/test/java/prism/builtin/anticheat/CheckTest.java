package prism.builtin.anticheat;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * One test per check: a made-up moment of a cheat doing what the check looks for must flag it, and
 * a player doing the same thing by hand must not. Run on every build.
 */
public final class CheckTest {
    private CheckTest() {}

    private static final List<String> failed = new ArrayList<>();
    private static int ran;

    /** {@code cheat}: whether this moment must flag {@code check}. */
    static void expect(String check, String what, boolean cheat, Consumer<Sim> moment) {
        Sim s = new Sim();
        moment.accept(s);
        ran++;
        if (s.flagged(check) != cheat) failed.add(check + " " + what + ": " + (cheat ? "not flagged" : "flagged") + "\n    " + s.report());
    }

    // ------------------------------------------------------------------ mining

    static final int END_STONE = 121 << 4, WOOD = 5 << 4;

    /**
     * Mines a block: the cracks grow a stage every {@code step} ticks up to {@code last}, and the block
     * goes {@code after} ticks after the last one.
     */
    static void mine(Sim s, int id, int x, int y, int z, int last, int step, int after) {
        for (int st = 0; st <= last; st++) {
            s.crack(id, x, y, z, st);
            s.ticks(st == last ? after : step);
        }
        s.block(x, y, z, 0);
        s.crack(id, x, y, z, -1);
    }

    static void fastMine() {
        for (boolean cheat : new boolean[] {true, false}) {
            expect("FastMine", cheat ? "breaks at 70%" : "breaks at 100%", cheat, s -> {
                s.fill(0, 64, 0, 4, 64, 0, END_STONE);
                int p = s.spawn("Miner", 2.5, 65, 1.5);
                s.hold(p, Sim.PICKAXE);
                s.ticks(10);
                mine(s, p, 2, 64, 0, cheat ? 6 : 9, 2, cheat ? 1 : 2);
                s.ticks(10);
            });
        }
    }

    static void breakDelay() {
        for (boolean cheat : new boolean[] {true, false}) {
            expect("BreakDelay", cheat ? "next block at once" : "next block after 6 ticks", cheat, s -> {
                s.fill(0, 64, 0, 6, 64, 0, WOOD);
                int p = s.spawn("Miner", 3.5, 65, 1.5);
                s.hold(p, 279);   // diamond axe
                s.ticks(10);
                for (int x = 0; x <= 6; x++) {
                    mine(s, p, x, 64, 0, 9, 1, 1);
                    s.ticks(cheat ? 1 : 7);
                }
                s.ticks(10);
            });
        }
    }

    static void autoTool() {
        for (boolean cheat : new boolean[] {true, false}) {
            expect("AutoTool", cheat ? "tool in on the tick mining starts, out when it breaks" : "tool in a moment before, kept after", cheat, s -> {
                s.fill(0, 64, 0, 6, 64, 0, END_STONE);
                int p = s.spawn("Miner", 3.5, 65, 1.5);
                s.hold(p, Sim.WOOL_ITEM);
                s.ticks(10);
                for (int x = 0; x <= 5; x++) {
                    if (cheat) {
                        s.hold(p, Sim.PICKAXE);
                        s.t += 1;
                        mine(s, p, x, 64, 0, 9, 2, 2);
                        s.hold(p, Sim.WOOL_ITEM);
                    } else {
                        s.hold(p, Sim.PICKAXE);
                        s.ticks(5);
                        mine(s, p, x, 64, 0, 9, 2, 2);
                        s.ticks(8);
                        s.hold(p, Sim.WOOL_ITEM);
                    }
                    s.ticks(20);
                }
            });
        }
    }

    // ------------------------------------------------------------------ blocks

    /** Puts a block down by someone: their swing, then the block (the swing and block arrive together). */
    static void place(Sim s, int id, int x, int y, int z, int state) {
        s.swing(id);
        s.block(x, y, z, state);
    }

    static void scaffold() {
        for (boolean cheat : new boolean[] {true, false}) {
            expect("Scaffold", cheat ? "a block under them every tick" : "a block every 5 ticks", cheat, s -> {
                s.bystander();
                s.fill(-3, 64, 0, 3, 64, 3, Sim.STONE);
                int p = s.spawn("Builder", 0.5, 65, 0.3);   // at the edge
                s.hold(p, Sim.WOOL_ITEM);
                s.look(p, 0, 80, true);
                s.ticks(10);
                int[][] spots = {{0, 64, -1}, {-1, 64, -1}, {1, 64, -1}, {0, 63, -1}, {-1, 63, -1}, {1, 63, -1}, {0, 62, -1}, {-1, 62, -1}};
                for (int[] b : spots) {
                    place(s, p, b[0], b[1], b[2], Sim.WOOL);
                    s.ticks(cheat ? 1 : 5);
                }
                s.ticks(20);
            });
        }
    }

    static void blockIn() {
        for (boolean cheat : new boolean[] {true, false}) {
            expect("AutoBlockIn", cheat ? "walls on every side in 0.25 s" : "walls on every side in 2 s", cheat, s -> {
                s.bystander();
                s.fill(-3, 64, -3, 3, 64, 3, Sim.STONE);
                int p = s.spawn("Hider", 0.5, 65, 0.5);
                s.hold(p, Sim.WOOL_ITEM);
                s.ticks(10);
                int[][] spots = {{1, 65, 0}, {0, 65, 1}, {-1, 65, 0}, {0, 65, -1}, {0, 67, 0}, {1, 66, 0}, {0, 66, 1}, {-1, 66, 0}, {0, 66, -1}};
                for (int[] b : spots) {
                    place(s, p, b[0], b[1], b[2], Sim.WOOL);
                    s.ticks(cheat ? 1 : 5);
                }
                s.ticks(20);
            });
        }
    }

    static void defend() {
        for (boolean cheat : new boolean[] {true, false}) {
            expect("AutoDefend", cheat ? "the 8 blocks round the bed in Myau's order" : "the same blocks in a hand's order", cheat, s -> {
                s.bystander();
                s.fill(-4, 63, -4, 5, 63, 5, Sim.STONE);
                s.e.world.set(0, 64, 0, Sim.BED);       // foot, facing south
                s.e.world.set(0, 64, 1, Sim.BED | 8);   // head
                int p = s.spawn("Defender", 3.5, 64, 0.5);
                s.hold(p, Sim.WOOL_ITEM);
                s.ticks(10);
                int[][] myau = {{1, 64, 0}, {-1, 64, 0}, {1, 64, 1}, {-1, 64, 1}, {0, 64, -1}, {0, 64, 2}, {0, 65, 0}, {0, 65, 1}};
                int[][] hand = {{0, 65, 0}, {0, 65, 1}, {1, 64, 0}, {0, 64, 2}, {-1, 64, 1}, {1, 64, 1}, {0, 64, -1}, {-1, 64, 0}};
                for (int[] b : cheat ? myau : hand) {
                    place(s, p, b[0], b[1], b[2], Sim.WOOL);
                    s.ticks(cheat ? 2 : 5);
                }
                s.ticks(20);
            });
        }
    }

    static void clutch() {
        for (boolean cheat : new boolean[] {true, false}) {
            expect("AutoClutch", cheat ? "a block under them all the way while knocked about in the air" : "a couple of blocks while knocked about", cheat, s -> {
                s.bystander();
                s.fill(-2, 69, -2, 2, 69, 2, Sim.STONE);
                int p = s.spawn("Clutcher", 0.5, 70, 0.5);
                int hitter = s.spawn("Hitter", -1.5, 70, 0.5);
                s.hold(p, Sim.WOOL_ITEM);
                s.ticks(10);
                // knocked off the edge over the void, and kept in the air by more hits
                double[] up = {0.4, 0.3, 0.2, 0.1, 0, -0.1, -0.2, -0.3};
                int[] last = {Integer.MIN_VALUE};
                for (int i = 0; i < 32; i++) {
                    if (i % 5 == 0) {
                        s.swing(hitter);
                        s.hurt(p);
                        s.velocity(p);
                    }
                    s.move(p, 0.3, up[i % 8], 0, false);
                    double[] at = s.at(p);
                    int cell = (int) Math.floor(at[0]);
                    if (at[0] > 3 && cheat && cell != last[0]) {
                        place(s, p, cell, 68, 0, Sim.WOOL);
                        place(s, p, cell, 68, 1, Sim.WOOL);
                        last[0] = cell;
                    }
                    if (at[0] > 3 && !cheat && (i == 12 || i == 24)) place(s, p, cell, 68, 0, Sim.WOOL);
                    s.tick();
                }
                s.ticks(20);
            });
        }
    }

    /**
     * Bridging backwards on a 1-wide bridge: walking back, crouching at the edge for {@code hold}
     * ticks while the next block goes down, standing up and walking on.
     */
    static void bridge(Sim s, int p, int blocks, int hold) {
        int edge = 0;   // the last block of the bridge (z)
        int crouched = -1;
        for (int i = 0; i < 400 && blocks > 0; i++) {
            boolean sneak = crouched >= 0;
            s.move(p, 0, 0, sneak ? -0.065 : -0.2, true);
            double z = s.at(p)[2];
            if (!sneak && z < edge - 0.05) {   // a tick from walking off: crouch, and the next block
                s.flags(p, 0x02);
                crouched = 0;
                place(s, p, 0, 64, edge - 1, Sim.WOOL);
                edge--;
                blocks--;
            } else if (sneak && ++crouched >= hold) {
                s.flags(p, 0);
                crouched = -1;
            }
            s.tick();
        }
        if (crouched >= 0) s.flags(p, 0);
    }

    static void eagle() {
        for (boolean cheat : new boolean[] {true, false}) {
            expect("Eagle", cheat ? "crouching exactly one tick at each block's edge" : "crouching for 4+ ticks at each block", cheat, s -> {
                s.bystander();
                s.fill(0, 64, 0, 0, 64, 5, Sim.STONE);
                int p = s.spawn("Bridger", 0.5, 65, 0.5);
                s.hold(p, Sim.WOOL_ITEM);
                s.look(p, 0, 78, true);
                s.ticks(10);
                bridge(s, p, 16, cheat ? 1 : 5);
                s.ticks(40);
            });
        }
    }

    // ------------------------------------------------------------------ moving

    /**
     * Knocked off an island over the void: flies off and falls. {@code freezeAt}: the tick where
     * their game stops for {@code freeze} ticks (nothing at all comes from them), -1 for none;
     * {@code hangLooking}: instead they hang still there while turning their head.
     */
    static void knockedOff(Sim s, int p, int freezeAt, int freeze, boolean hangLooking) {
        int hitter = s.spawn("Hitter", -0.5, 70, 0.5);
        s.swing(hitter);
        s.hurt(p);
        s.velocity(p);
        double vy = 0.42, yaw = 0;
        for (int i = 0; i < 60; i++) {
            if (i == freezeAt) {
                for (int k = 0; k < freeze; k++) {
                    if (hangLooking && k % 3 == 0) s.look(p, yaw += 9, 20, false);
                    s.tick();
                }
            }
            s.move(p, i < 10 ? 0.35 : 0.05, vy, 0, false);
            vy = (vy - 0.08) * 0.98;
            s.tick();
        }
    }

    static void timer() {
        for (boolean cheat : new boolean[] {true, false}) {
            expect("Timer", cheat ? "frozen in mid-air for 1.5 s after a knock" : "falls the whole way", cheat, s -> {
                s.bystander();
                s.fill(-3, 69, -2, 1, 69, 2, Sim.STONE);
                int p = s.spawn("Faller", 0.5, 70, 0.5);
                s.ticks(10);
                knockedOff(s, p, cheat ? 14 : -1, 30, false);
                s.ticks(10);
            });
        }
    }

    static void stasis() {
        for (boolean cheat : new boolean[] {true, false}) {
            expect("Stasis", cheat ? "hangs still in mid-air while turning their head" : "turns their head while falling", cheat, s -> {
                s.bystander();
                s.fill(-3, 69, -2, 1, 69, 2, Sim.STONE);
                int p = s.spawn("Hanger", 0.5, 70, 0.5);
                s.ticks(10);
                if (cheat) knockedOff(s, p, 14, 30, true);
                else {
                    int hitter = s.spawn("Hitter", -0.5, 70, 0.5);
                    s.swing(hitter);
                    s.hurt(p);
                    s.velocity(p);
                    double vy = 0.42, yaw = 0;
                    for (int i = 0; i < 60; i++) {
                        s.move(p, i < 10 ? 0.35 : 0.05, vy, 0, false);
                        if (i % 3 == 0) s.look(p, yaw += 9, 20, false);
                        vy = (vy - 0.08) * 0.98;
                        s.tick();
                    }
                }
                s.ticks(10);
            });
        }
    }

    /** Hit while standing: lifted by the knockback, or (reset) jumping on that tick, which lifts higher. */
    static void takeHit(Sim s, int p, int hitter, boolean reset) {
        s.swing(hitter);
        s.hurt(p);
        s.velocity(p);
        s.tick();
        double[] up = reset ? new double[] {13 / 32.0, 0.33, 0.25, 0.17, 0.09, 0.01} : new double[] {11 / 32.0, 0.27, 0.19, 0.11, 0.03};
        double total = 0;
        for (double d : up) { s.move(p, 0.08, d, 0, false); total += d; s.tick(); }
        double vy = -0.08;
        while (total > 0) {
            double d = Math.max(-total, vy);
            total += d;
            s.move(p, 0.05, d, 0, total <= 0);
            vy = (vy - 0.08) * 0.98;
            s.tick();
        }
        s.ticks(10);
    }

    static void jumpReset() {
        for (boolean cheat : new boolean[] {true, false}) {
            expect("JumpReset", cheat ? "jumps the tick every knockback lands" : "jumps on half the hits", cheat, s -> {
                s.bystander();
                s.fill(-5, 69, -5, 20, 69, 5, Sim.STONE);
                int p = s.spawn("Fighter", 0.5, 70, 0.5);
                int hitter = s.spawn("Hitter", -1.5, 70, 0.5);
                s.ticks(10);
                for (int i = 0; i < 10; i++) takeHit(s, p, hitter, cheat || i % 2 == 0);
            });
        }
    }

    // ------------------------------------------------------------------ fighting

    static final int USE = 0x10;

    static void blockHit() {
        for (boolean cheat : new boolean[] {true, false}) {
            expect("BlockHit", cheat ? "blocks one tick after every hit" : "blocks after half the hits, at different times", cheat, s -> {
                s.bystander();
                s.fill(-5, 69, -5, 5, 69, 5, Sim.STONE);
                int p = s.spawn("Fighter", 0.5, 70, 0.5);
                int q = s.spawn("Target", 2.5, 70, 0.5);
                s.hold(p, Sim.SWORD);
                s.ticks(10);
                for (int i = 0; i < 12; i++) {
                    s.swing(p);
                    s.hurt(q);
                    int blockAfter = cheat ? 1 : i % 2 == 0 ? 1 + (i % 3) : -1;
                    for (int k = 1; k <= 10; k++) {
                        s.tick();
                        if (k == blockAfter) s.flags(p, USE);
                        if (blockAfter > 0 && k == blockAfter + 4) s.flags(p, 0);
                    }
                }
                s.ticks(20);
            });
        }
    }

    static void autoBlock() {
        for (boolean cheat : new boolean[] {true, false}) {
            expect("AutoBlock", cheat ? "unblocks for one tick to hit" : "unblocks for 4 ticks to hit", cheat, s -> {
                s.bystander();
                s.fill(-5, 69, -5, 5, 69, 5, Sim.STONE);
                int p = s.spawn("Fighter", 0.5, 70, 0.5);
                int q = s.spawn("Target", 2.5, 70, 0.5);
                s.hold(p, Sim.SWORD);
                s.ticks(10);
                s.flags(p, USE);
                s.ticks(5);
                for (int i = 0; i < 16; i++) {
                    s.flags(p, 0);
                    if (!cheat) s.ticks(2);
                    s.swing(p);
                    s.hurt(q);
                    s.ticks(cheat ? 1 : 2);
                    s.flags(p, USE);
                    s.ticks(8);
                }
                s.ticks(20);
            });
        }
    }

    /** Kill aura: the head jumps straight from one player to the other each hit; by hand it turns over a few ticks. */
    static void killAura() {
        for (boolean cheat : new boolean[] {true, false}) {
            expect("KillAura", cheat ? "head snaps between two players every hit" : "head turns between two players over 4 ticks", cheat, s -> {
                s.bystander();
                s.fill(-5, 69, -5, 5, 69, 5, Sim.STONE);
                int p = s.spawn("Fighter", 0.5, 70, 0.5);
                int a = s.spawn("North", 0.5, 70, 3.5);    // yaw 0
                int b = s.spawn("East", 3.5, 70, 0.5);     // yaw -90
                s.hold(p, Sim.SWORD);
                s.look(p, 0, 0, true);
                s.ticks(10);
                double yaw = 0;
                for (int i = 0; i < 12; i++) {
                    double to = i % 2 == 0 ? -90 : 0;
                    int steps = cheat ? 1 : 4;
                    for (int k = 1; k <= steps; k++) {
                        s.look(p, yaw + (to - yaw) * k / steps, 0, true);
                        if (k == steps) { s.swing(p); s.hurt(to == 0 ? a : b); }
                        s.tick();
                    }
                    yaw = to;
                    s.look(p, yaw, 0, true);
                    s.tick();
                }
                s.ticks(20);
            });
        }
    }

    /** KB displace: the head turns 90° away for the one update a hit goes out with, then straight back. */
    static void displace() {
        for (boolean cheat : new boolean[] {true, false}) {
            expect("Displace", cheat ? "head turns away for the hit's update" : "head drifts a little while hitting", cheat, s -> {
                s.bystander();
                s.fill(-5, 69, -5, 5, 69, 5, Sim.STONE);
                int p = s.spawn("Fighter", 0.5, 70, 0.5);
                int q = s.spawn("Target", 3.5, 70, 0.5);   // yaw -90
                s.hold(p, Sim.SWORD);
                for (int i = 0; i < 10; i++) { s.look(p, -90, 0, true); s.tick(); }
                for (int i = 0; i < 6; i++) {
                    s.look(p, cheat ? 0 : -90 + (i % 2 == 0 ? 12 : -12), 0, true);
                    s.swing(p);
                    s.hurt(q);
                    s.tick();
                    for (int k = 0; k < 10; k++) { s.look(p, -90, 0, true); s.tick(); }
                }
                s.ticks(20);
            });
        }
    }

    /** Anti fireball: the head snaps onto a fireball in one update and hits it back; by hand it turns over several. */
    static void antiFireball() {
        for (boolean cheat : new boolean[] {true, false}) {
            expect("AntiFireball", cheat ? "head snaps 90° onto each fireball" : "head turns onto each fireball over 5 ticks", cheat, s -> {
                s.bystander();
                s.fill(-5, 69, -5, 5, 69, 5, Sim.STONE);
                int p = s.spawn("Fighter", 0.5, 70, 0.5);
                s.ticks(10);
                for (int n = 0; n < 3; n++) {
                    for (int i = 0; i < 20; i++) { s.look(p, 0, 0, true); s.tick(); }
                    // flying at them along -x, a block a tick
                    int fb = s.object(63, 10.5, 71.6, 0.5, -8000, 0, 0);
                    int steps = cheat ? 1 : 5;
                    for (int i = 1; i <= 7; i++) {
                        int k = i - (7 - steps);
                        s.look(p, k > 0 ? -90.0 * k / steps : 0, 0, true);
                        if (i == 7) {
                            s.swing(p);
                            s.objectSpeed(fb, 8000, 0, 0);   // sent back the way they look
                        }
                        s.tick();
                    }
                }
                s.ticks(20);
            });
        }
    }

    /** A Displace point that doesn't flag leaves Kill Aura on; one that flags mutes it for a moment. */
    static void overlap() {
        Engine e = new Engine((p, check, vl, reason, t) -> { }, new Cfg());
        Engine.Player p = new Engine.Player(1, "u", 0);
        e.addDisplace(p, 1, "small turn", 1000);
        ran++;
        if (p.displaceFlagAt != 0) failed.add("Displace overlap: a point under the limit muted Kill Aura");
        e.addDisplace(p, 1, "small turn", 1500);
        ran++;
        if (p.displaceFlagAt != 1500) failed.add("Displace overlap: a flag didn't mute Kill Aura");
    }

    public static void main(String[] args) {
        blockHit();
        autoBlock();
        jumpReset();
        timer();
        stasis();
        eagle();
        clutch();
        defend();
        scaffold();
        blockIn();
        fastMine();
        breakDelay();
        autoTool();
        killAura();
        displace();
        antiFireball();
        overlap();
        for (String f : failed) System.err.println("FAIL " + f);
        if (!failed.isEmpty()) System.exit(1);
        System.out.println("check test ok (" + ran + " moments)");
    }
}
