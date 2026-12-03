package prism.builtin.anticheat;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Number helpers that give exactly what the proxy's JavaScript checks give, so the same game
 * flags the same way here: JavaScript's Math.hypot (V8's), Math.round, toFixed and how it
 * prints a number.
 */
final class Js {
    private Js() {}

    /** V8's Math.hypot: scaled to the largest value, Kahan-summed. */
    static double hypot(double... v) {
        double max = 0;
        boolean nan = false;
        for (double x : v) {
            if (Double.isNaN(x)) nan = true;
            else if (Math.abs(x) > max) max = Math.abs(x);
        }
        if (max == Double.POSITIVE_INFINITY) return Double.POSITIVE_INFINITY;
        if (nan) return Double.NaN;
        if (max == 0) return 0;
        double sum = 0, comp = 0;
        for (double x : v) {
            double n = Math.abs(x) / max;
            double summand = n * n - comp;
            double pre = sum + summand;
            comp = (pre - sum) - summand;
            sum = pre;
        }
        return Math.sqrt(sum) * max;
    }

    static double hypot(double a, double b) { return hypot(new double[] {a, b}); }

    static double hypot(double a, double b, double c) { return hypot(new double[] {a, b, c}); }

    /** Math.round: halves go up (towards +infinity). */
    static double round(double x) {
        if (Double.isNaN(x) || Double.isInfinite(x)) return x;
        return Math.round(x);
    }

    static double sign(double x) { return Double.isNaN(x) ? x : x > 0 ? 1 : x < 0 ? -1 : x; }

    /** Number.prototype.toFixed. */
    static String fixed(double x, int digits) {
        if (Double.isNaN(x)) return "NaN";
        if (Math.abs(x) >= 1e21) return num(x);
        if (x < 0) return "-" + new BigDecimal(-x).setScale(digits, RoundingMode.HALF_UP).toPlainString();
        return new BigDecimal(x).setScale(digits, RoundingMode.HALF_UP).toPlainString();
    }

    /** String(number). */
    static String num(double x) {
        if (Double.isNaN(x)) return "NaN";
        if (Double.isInfinite(x)) return x > 0 ? "Infinity" : "-Infinity";
        if (x == 0) return "0";
        if (x == Math.rint(x) && Math.abs(x) < 1e21) return new BigDecimal(x).toPlainString();
        BigDecimal b = new BigDecimal(Double.toString(x));
        double a = Math.abs(x);
        if (a >= 1e-6 && a < 1e21) return b.stripTrailingZeros().toPlainString();
        // JavaScript's exponent form: 1.5e-7
        String s = b.stripTrailingZeros().toString().replace("E", "e");
        return s.contains("e-") || s.contains("e+") ? s : s.replace("e", "e+");
    }

    static double wrap(double a) {
        a %= 360;
        if (a > 180) a -= 360;
        if (a < -180) a += 360;
        return a;
    }

    static double adiff(double a, double b) { return Math.abs(wrap(a - b)); }

    static final double DEG = 180 / Math.PI;

    static double yawTo(double dx, double dz) { return StrictMath.atan2(-dx, dz) * DEG; }

    static double floor(double x) { return Math.floor(x); }

    /** A JavaScript number used as a 32-bit int (bit operations). */
    static int i32(double x) {
        if (Double.isNaN(x) || Double.isInfinite(x)) return 0;
        return (int) (long) x;
    }
}
