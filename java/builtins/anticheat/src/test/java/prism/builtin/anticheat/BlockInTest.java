package prism.builtin.anticheat;

/**
 * Auto Block-In's "5 blocks on 3 sides" rule: a row of blocks spammed in front of someone (across
 * the cells they stand over, plus its corners) is one side and must not flag; an L of walls with a
 * corner (dataplugssss, a real block-in) still does.
 */
public final class BlockInTest {
    private BlockInTest() {}

    static int run(double px, double pz, int[][] blocks) {
        int[] flags = {0};
        Engine e = new Engine((p, check, vl, reason, t) -> { }, new Cfg());
        e.trace = (p, check, amount, reason, at, limit) -> { if (check.equals("AutoBlockIn")) flags[0]++; };
        Engine.Player p = new Engine.Player(1, "u", 0);
        Engine.Pos pos = new Engine.Pos(0, px, 74, pz, true);
        double t = 1e12;
        for (int[] b : blocks) {
            t += 45;
            Engine.Place pl = new Engine.Place();
            pl.t = t; pl.x = b[0]; pl.y = b[1]; pl.z = b[2];
            e.checkBlockInRing(p, pl, pos, 74);
        }
        return flags[0];
    }

    public static void main(String[] args) {
        int failed = 0;
        int wall = run(39.5, 51.8, new int[][] {{40, 74, 50}, {40, 74, 51}, {40, 74, 52}, {40, 74, 53}, {40, 75, 51}, {40, 75, 52}});
        if (wall != 0) { failed++; System.err.println("FAIL front wall flagged"); }
        int ell = run(39.69, 51.78, new int[][] {{40, 75, 51}, {40, 75, 52}, {40, 74, 50}, {39, 74, 50}, {39, 75, 50}});
        if (ell != 1) { failed++; System.err.println("FAIL block-in not flagged"); }
        if (failed > 0) System.exit(1);
        System.out.println("block-in test ok");
    }
}
