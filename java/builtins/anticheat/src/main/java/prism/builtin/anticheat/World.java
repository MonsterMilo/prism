package prism.builtin.anticheat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The blocks around you, read from the chunk packets Hypixel sends (block state ids: id << 4 | meta).
 * Kept apart from the game's own world so the checks can run on the network thread.
 */
final class World {
    static final int BED = 26;

    static final class Column {
        final int cx, cz;
        final char[][] sections = new char[16][];
        List<Engine.Bed> beds;

        Column(int cx, int cz) { this.cx = cx; this.cz = cz; }
    }

    final Map<Long, Column> chunks = new HashMap<>();

    void clear() { chunks.clear(); }

    static long key(int cx, int cz) { return cx * 65536L + cz; }

    /**
     * One chunk column from a chunk packet's data. {@code sky}: whether sky light follows the
     * block light (null: worked out from the data's length). Returns the bytes it read.
     */
    int column(int cx, int cz, boolean groundUp, int bitMap, byte[] buf, int off, int len, Boolean sky) {
        int n = 0;
        for (int i = 0; i < 16; i++) if ((bitMap & (1 << i)) != 0) n++;
        long k = key(cx, cz);
        Column col = chunks.get(k);
        if (groundUp) {
            if (bitMap == 0) { chunks.remove(k); return 0; }
            col = new Column(cx, cz);
            chunks.put(k, col);
        } else if (col == null) { col = new Column(cx, cz); chunks.put(k, col); }
        int p = 0;
        for (int i = 0; i < 16; i++) {
            if ((bitMap & (1 << i)) == 0) continue;
            if (p + 8192 > len) return len;
            char[] sec = new char[4096];
            for (int j = 0; j < 4096; j++) sec[j] = (char) ((buf[off + p + j * 2] & 0xff) | ((buf[off + p + j * 2 + 1] & 0xff) << 8));
            col.sections[i] = sec;
            p += 8192;
        }
        col.beds = null;
        p += n * 2048;
        boolean hasSky = sky != null ? sky : (len - p - (groundUp ? 256 : 0)) >= n * 2048;
        if (hasSky) p += n * 2048;
        if (groundUp) p += 256;
        return p;
    }

    /** S21: one column. */
    void chunk(int cx, int cz, boolean groundUp, int bitMap, byte[] data) {
        try { column(cx, cz, groundUp, bitMap, data, 0, data.length, null); } catch (RuntimeException e) { /* bad chunk */ }
    }

    /** S26: several columns, their data back to back. */
    void bulk(int[] xs, int[] zs, int[] bitMaps, byte[] data, boolean sky) {
        try {
            int p = 0;
            for (int i = 0; i < xs.length; i++) p += column(xs[i], zs[i], true, bitMaps[i], data, p, data.length - p, sky);
        } catch (RuntimeException e) { /* bad chunk */ }
    }

    /** S26 read from the packet's fields: each column's data on its own. */
    void columns(int[] xs, int[] zs, int[] bitMaps, byte[][] data, boolean sky) {
        for (int i = 0; i < xs.length; i++) {
            try { column(xs[i], zs[i], true, bitMaps[i], data[i], 0, data[i].length, sky); } catch (RuntimeException e) { /* bad chunk */ }
        }
    }

    /** A block's state, 0 for air, -1 where we have no chunk. */
    int get(int x, int y, int z) {
        if (y < 0 || y > 255) return 0;
        Column col = chunks.get(key(x >> 4, z >> 4));
        if (col == null) return -1;
        char[] sec = col.sections[y >> 4];
        return sec != null ? sec[((y & 15) << 8) | ((z & 15) << 4) | (x & 15)] : 0;
    }

    void set(int x, int y, int z, int state) {
        if (y < 0 || y > 255) return;
        Column col = chunks.get(key(x >> 4, z >> 4));
        if (col == null) return;
        char[] sec = col.sections[y >> 4];
        if (sec == null) {
            if (state == 0) return;
            sec = col.sections[y >> 4] = new char[4096];
        }
        int i = ((y & 15) << 8) | ((z & 15) << 4) | (x & 15);
        if ((sec[i] >> 4) == BED || (state >> 4) == BED) col.beds = null;
        sec[i] = (char) state;
    }

    boolean known(int x, int z) { return chunks.containsKey(key(x >> 4, z >> 4)); }

    boolean solidAt(int x, int y, int z) {
        int s = get(x, y, z);
        return s > 0 && Engine.solid(s);
    }

    /** Beds (their foot) in a column. */
    static List<Engine.Bed> bedsIn(Column col) {
        List<Engine.Bed> out = new ArrayList<>();
        for (int s = 0; s < 16; s++) {
            char[] sec = col.sections[s];
            if (sec == null) continue;
            for (int j = 0; j < 4096; j++) {
                if ((sec[j] >> 4) != BED) continue;
                int meta = sec[j] & 15;
                if ((meta & 8) != 0) continue;   // head: take the foot
                int x = (col.cx << 4) | (j & 15), z = (col.cz << 4) | ((j >> 4) & 15), y = (s << 4) | (j >> 8);
                int dir = meta & 3;   // 0 south(+z) 1 west(-x) 2 north(-z) 3 east(+x)
                int hx = x + (dir == 3 ? 1 : dir == 1 ? -1 : 0), hz = z + (dir == 0 ? 1 : dir == 2 ? -1 : 0);
                out.add(new Engine.Bed(x, y, z, hx, hz, dir));
            }
        }
        return out;
    }
}
