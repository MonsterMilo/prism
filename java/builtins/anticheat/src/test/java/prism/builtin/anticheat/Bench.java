package prism.builtin.anticheat;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Runs a recording (.mcpr) through the checks the way the proxy's bench did (ac-bench/run.js), and
 * prints its flags as one line of JSON, so the two can be compared flag for flag.
 *
 * <p>usage: {@code java prism.builtin.anticheat.Bench <file.mcpr>...}
 */
public final class Bench {
    private Bench() {}

    private static final Pattern GAME_START = Pattern.compile("Protect your bed and destroy the enemy beds");

    public static void main(String[] args) throws Exception {
        for (String a : args) System.out.println(run(new File(a)));
    }

    static String run(File file) throws Exception {
        String meta;
        byte[] buf;
        try (ZipFile z = new ZipFile(file)) {
            meta = new String(read(z, "metaData.json"), StandardCharsets.UTF_8);
            buf = read(z, "recording.tmcpr");
        }
        int selfId = (int) number(meta, "selfId");
        double duration = number(meta, "duration");
        final double t0 = 1e12;
        final double[] now = {0};
        final boolean[] started = {false};
        List<String> flags = new ArrayList<>();
        Adapter ac = new Adapter(new Cfg(), (p, name, check, vl, reason, t) -> flags.add("{\"s\":" + Js.num(Double.parseDouble(Js.fixed((now[0] - t0) / 1000, 1)))
                + ",\"name\":" + str(name) + ",\"check\":" + str(check) + ",\"vl\":" + Js.num(vl) + ",\"reason\":" + str(reason)
                + ",\"started\":" + started[0] + "}"));
        ac.engine.inferGround = false;
        ac.spawnVelocity = false;
        if (Boolean.getBoolean("trace")) {
            ac.engine.trace = (p, check, amount, reason, t, limit) -> System.err.println(Js.fixed((t - t0) / 1000, 3) + " "
                    + (p.name != null ? p.name : String.valueOf(p.id)) + " " + check + " " + Js.num(amount) + " " + Js.num(limit) + " " + (reason == null ? "undefined" : reason));
        }
        // the recorder: you aren't on the tab list's teams it can tell
        ac.myName = null;
        ac.selfEid = selfId;
        int selfHeld = -1, n = 0;
        int off = 0;
        while (off + 8 <= buf.length) {
            int t = i32(buf, off), len = i32(buf, off + 4);
            int start = off + 8;
            off += 8 + len;
            if (len < 1 || start + len > buf.length) continue;
            Wire.Pk p;
            int[] idLen = varint(buf, start, start + len);
            if (idLen == null) continue;
            try {
                p = Wire.parse(idLen[0], buf, start + idLen[1], len - idLen[1]);
            } catch (RuntimeException e) {
                continue;
            }
            if (p == null) continue;
            now[0] = t0 + t;
            double tt = now[0];
            ac.track(p);
            if (p.name.equals("chat") && GAME_START.matcher(p.message).find()) {
                started[0] = true;
                ac.engine.clearScores();
            }
            // You: the recorder puts you in as an entity. Live, you're never one.
            if (hasEntityId(p.name) && p.entityId == selfId && !p.name.equals("login")) {
                if (p.name.equals("entity_teleport")) { ac.self(p.x / 32, p.y / 32, p.z / 32, tt); continue; }
                if (p.name.equals("entity_equipment") && p.slot == 0) { selfHeld = p.itemId; continue; }
                if (p.name.equals("animation") && p.animation == 0) { if (selfHeld > 0 && selfHeld < 256) ac.selfPlace(tt); continue; }
                if (!p.name.equals("animation") && !p.name.equals("entity_status")) continue;
            }
            ac.packet(p, tt, tt);
            n++;
        }
        return "{\"file\":" + str(file.getName()) + ",\"mins\":" + Js.num(Double.parseDouble(Js.fixed(duration / 60000, 1))) + ",\"packets\":" + n
                + ",\"flags\":[" + String.join(",", flags) + "]}";
    }

    /** Packets with an entityId field (as the proxy's library names it). */
    private static boolean hasEntityId(String name) {
        switch (name) {
            case "login": case "entity_equipment": case "animation": case "named_entity_spawn": case "spawn_entity":
            case "entity_velocity": case "rel_entity_move": case "entity_look": case "entity_move_look": case "entity_teleport":
            case "entity_head_rotation": case "entity_status": case "entity_metadata": case "entity_effect":
            case "update_attributes": case "block_break_animation":
                return true;
            default:
                return false;
        }
    }

    private static byte[] read(ZipFile z, String name) throws Exception {
        ZipEntry e = z.getEntry(name);
        try (InputStream in = z.getInputStream(e)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[1 << 16];
            for (int r; (r = in.read(b)) > 0; ) out.write(b, 0, r);
            return out.toByteArray();
        }
    }

    private static double number(String json, String key) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*(-?[0-9.eE+]+)").matcher(json);
        return m.find() ? Double.parseDouble(m.group(1)) : 0;
    }

    private static int i32(byte[] b, int p) {
        return ((b[p] & 0xff) << 24) | ((b[p + 1] & 0xff) << 16) | ((b[p + 2] & 0xff) << 8) | (b[p + 3] & 0xff);
    }

    /** {value, bytes read}, or null. */
    private static int[] varint(byte[] b, int p, int end) {
        int v = 0;
        for (int i = 0; i < 5 && p + i < end; i++) {
            int c = b[p + i] & 0xff;
            v |= (c & 0x7f) << (7 * i);
            if ((c & 0x80) == 0) return new int[] {v, i + 1};
        }
        return null;
    }

    static String str(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }
}
