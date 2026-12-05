package prism.builtin.anticheat;

import java.util.ArrayList;
import java.util.List;

/**
 * A player sinking through a cobweb that hangs over the void (1.8.9 web physics; Hypixel sends a
 * move only once it adds up to 4/32 of a block, or every 60 ticks) must not flag Stasis or Timer,
 * whether they turn their head or not, or break the web on the way. Hanging still in mid-air away
 * from any web must still flag.
 */
public final class WebTest {
    private WebTest() {}

    static List<String> run(String sc, boolean quiet) {
        List<String> flags = new ArrayList<>();
        Engine e = new Engine((p, check, vl, reason, t) -> { }, new Cfg());
        e.trace = (p, check, amount, reason, at, limit) -> { if (check.equals("Stasis") || check.equals("Timer")) flags.add(p.name + " " + check + ": " + reason); };
        double[] t = {1e12};
        for (int cx = -3; cx <= 2; cx++) for (int cz = -2; cz <= 1; cz++) e.world.chunks.put(World.key(cx, cz), new World.Column(cx, cz));
        for (int x = -30; x <= -20; x++) for (int z = -5; z <= 5; z++) e.world.set(x, 60, z, 1 << 4);
        if (sc.equals("cheat")) e.world.set(2, 74, 0, 30 << 4);
        else e.world.set(0, 70, 0, 30 << 4);
        int id = 7;
        Ev other = new Ev(); other.id = 9; other.uuid = "u2"; other.name = "other"; other.x = -25; other.y = 61; other.z = 0;
        e.feed("spawn", other, t[0]);
        double px = 0.5, py = 76, pz = 0.5, sentY = py, my = 0, yaw = 0;
        Ev sp = new Ev(); sp.id = id; sp.uuid = "u1"; sp.name = "webby"; sp.x = px; sp.y = py; sp.z = pz;
        e.feed("spawn", sp, t[0]);
        boolean inWeb = false;
        for (int tick = 1; tick < 1200 && py > 0; tick++) {
            t[0] += 50;
            double mv = inWeb ? my * 0.05 : my;
            if (sc.equals("cheat") && tick > 20 && tick < 200) { mv = 0; my = 0; }
            py += mv;
            if (inWeb) my = 0;
            my = (my - 0.08) * 0.98;
            inWeb = false;
            for (double y = py + 0.001; y <= py + 1.8; y += 0.2) {
                int s = e.world.get((int) Math.floor(px), (int) Math.floor(y), (int) Math.floor(pz));
                if (s > 0 && (s >> 4) == 30) inWeb = true;
            }
            if (sc.equals("break") && tick == 400) {
                Ev sw = new Ev(); sw.id = id; e.feed("swing", sw, t[0]);
                Ev b = new Ev(); b.x = 0; b.y = 70; b.z = 0; b.state = 0; e.feed("block", b, t[0]);
            }
            int dy = (int) Math.floor(py * 32) - (int) Math.floor(sentY * 32);
            if (Math.abs(dy) >= 4 || tick % 60 == 0) {
                Ev m = new Ev(); m.id = id; m.dy = dy / 32.0; m.onGround = false;
                e.feed("move", m, t[0]);
                sentY += dy / 32.0;
            }
            Ev o = new Ev(); o.id = 9; o.dx = tick % 2 == 1 ? 0.2 : -0.2; o.onGround = true;
            e.feed("move", o, t[0]);
            if (!quiet && tick % 3 == 0) {
                yaw += 7;
                Ev l = new Ev(); l.id = id; l.yaw = yaw; l.pitch = 10.0;
                e.feed("look", l, t[0]);
            }
        }
        return flags;
    }

    public static void main(String[] args) {
        int failed = 0;
        for (String sc : new String[] {"web", "break", "cheat"}) for (boolean quiet : new boolean[] {false, true}) {
            List<String> f = run(sc, quiet);
            boolean want = sc.equals("cheat");
            if (f.isEmpty() == want) { failed++; System.err.println("FAIL " + sc + (quiet ? " quiet" : "") + ": " + f); }
        }
        if (failed > 0) System.exit(1);
        System.out.println("web test ok");
    }
}
