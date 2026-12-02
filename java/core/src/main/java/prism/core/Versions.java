package prism.core;

/**
 * Compares versions like "1.10.0" > "1.9.2". Tolerant, because plugin authors write versions many
 * ways: a leading "v" is ignored, a part that isn't a plain number counts by its leading digits
 * ("2rc" is 2), and a version with a "-suffix" comes before the same version without one
 * ("1.2.0-beta" < "1.2.0"). The app's catalog code (catalog.rs) follows the same rules.
 */
final class Versions {
    private Versions() {}

    static int compare(String a, String b) {
        String[] x = split(a), y = split(b);
        String[] cx = x[0].split("\\."), cy = y[0].split("\\.");
        for (int i = 0; i < Math.max(cx.length, cy.length); i++) {
            long p = i < cx.length ? num(cx[i]) : 0, q = i < cy.length ? num(cy[i]) : 0;
            if (p != q) return p > q ? 1 : -1;
        }
        boolean px = x[1] != null, py = y[1] != null;
        if (px != py) return px ? -1 : 1;   // a pre-release comes first
        return px ? Integer.signum(x[1].compareToIgnoreCase(y[1])) : 0;
    }

    /** {core, suffix or null}. */
    private static String[] split(String v) {
        v = v == null ? "" : v.trim();
        if (v.startsWith("v") || v.startsWith("V")) v = v.substring(1);
        int dash = v.indexOf('-');
        return dash < 0 ? new String[] {v, null} : new String[] {v.substring(0, dash), v.substring(dash + 1)};
    }

    private static long num(String s) {
        long n = 0;
        for (int i = 0; i < s.length() && i < 18 && Character.isDigit(s.charAt(i)); i++) n = n * 10 + (s.charAt(i) - '0');
        return n;
    }
}
