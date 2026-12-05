package prism.builtin.anticheat;

/**
 * Quick checks of the pieces that must give exactly what the proxy's JavaScript gave (run by
 * {@code gradle check}). The checks themselves are compared with the proxy's on recordings by
 * {@link Bench}.
 */
public final class SelfTest {
    private SelfTest() {}

    private static int failed;

    private static void eq(Object want, Object got, String what) {
        if (!String.valueOf(want).equals(String.valueOf(got))) {
            failed++;
            System.err.println("FAIL " + what + ": want '" + want + "', got '" + got + "'");
        }
    }

    public static void main(String[] args) {
        // JavaScript's String(number) and toFixed
        eq("2", Js.num(2.0), "num 2");
        eq("2.5", Js.num(2.5), "num 2.5");
        eq("0.1", Js.num(0.1), "num 0.1");
        eq("1.5e-7", Js.num(1.5e-7), "num 1.5e-7");
        eq("-3", Js.num(-3.0), "num -3");
        eq("0.3", Js.fixed(0.25, 1), "fixed 0.25");      // the double is just over 0.25: rounds up
        eq("1.00", Js.fixed(1.005, 2), "fixed 1.005");   // just under: rounds down, like V8
        eq("-0.5", Js.fixed(-0.45, 1), "fixed -0.45");
        eq("3", Js.num(Js.round(2.5)), "round 2.5");
        eq("-2", Js.num(Js.round(-2.5)), "round -2.5");
        eq("5", Js.num(Js.hypot(3, 4)), "hypot");
        // angles
        eq("-170", Js.num(Js.wrap(190)), "wrap");
        eq("20", Js.num(Js.adiff(170, -170)), "adiff");
        // block positions (signed)
        Wire.Pk p = new Wire.Pk();
        long v = ((long) (-5 & 0x3ffffff) << 38) | ((long) (70 & 0xfff) << 26) | (-1200 & 0x3ffffff);
        byte[] b = new byte[8];
        for (int i = 0; i < 8; i++) b[i] = (byte) (v >> (56 - 8 * i));
        new Wire.In(b, 0, 8).pos(p);
        eq("-5 70 -1200", p.bx + " " + p.by + " " + p.bz, "position");
        // a packet that runs short is left out
        try {
            Wire.parse(0x15, new byte[] {5, 1}, 0, 2);
            eq("throws", "parsed", "short packet");
        } catch (RuntimeException expected) {
            // good
        }
        // teams: by name, or by the team letter's colour
        Adapter.Team red = new Adapter.Team("Red2");
        eq("red", Adapter.teamKey(red), "team by name");
        Adapter.Team letter = new Adapter.Team("abc");
        letter.prefix = "§a§lG ";
        eq("a", Adapter.teamKey(letter), "team by letter");
        Adapter.Team rank = new Adapter.Team("vip");
        rank.prefix = "§a[VIP] ";
        eq("null", Adapter.teamKey(rank), "rank team");
        // the replay's bar: speed, a jump back
        ReplayClock c = new ReplayClock(1000);
        eq("null", c.bar("Playing 00:31 / 30:33 1.0x", 1000), "first bar");
        c.bar("Playing 00:32 / 30:33 2.0x", 2000);
        eq("2.0", String.valueOf(c.speed), "speed");
        eq("true", c.changed && !c.normal(), "2x isn't normal");
        eq("4000.0", String.valueOf(c.now(3000)), "replay time at 2x");
        ReplayClock.Jump j = c.bar("Playing 00:05 / 30:33 2.0x", 3000);
        eq("true", j != null && j.back, "jump back");
        eq("00:05", c.label(), "label");
        c.bar("Playing 00:06 / 30:33 1.0x", 4000);
        eq("true", c.changed && c.normal(), "back to 1x");
        c.bar("Playing 00:07 / 30:33 1.0x", 5000);
        eq("false", c.changed, "same speed");
        c.bar("Paused 00:07 / 30:33 1.0x", 6000);
        eq("true", c.changed && !c.normal(), "paused");
        if (failed > 0) {
            System.err.println(failed + " failed");
            System.exit(1);
        }
        System.out.println("anticheat self test ok");
    }
}
