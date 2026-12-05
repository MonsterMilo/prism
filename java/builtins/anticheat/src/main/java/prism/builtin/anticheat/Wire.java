package prism.builtin.anticheat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads the 1.8.9 packets the checks use, from their bytes on the wire (the packet's id taken
 * off). Live, Prism writes each packet back to bytes first; a recording (.mcpr) already holds
 * them. So the game and a recording go through the same reader, the one the proxy's checks
 * were tuned on. A packet that runs short throws, and is left out.
 */
final class Wire {
    private Wire() {}

    /** One packet's fields; only the ones its kind has are set. */
    static final class Pk {
        String name;
        int entityId;
        /** positions: raw (fixed-point ints for entities, floats/doubles elsewhere) */
        double x, y, z;
        int yaw, pitch, headYaw;
        int dX, dY, dZ;
        boolean onGround;
        String uuid;
        int currentItem;
        /** entity metadata: how many entries, and entry 0's value when there is one */
        int metaCount;
        Integer meta0;
        int type;
        int intField;
        Integer vx, vy, vz;
        int[] ids;
        int animation, status;
        float health;
        int effectId, duration;
        int slot, itemId, itemDamage;
        boolean hasItem;
        boolean hasSpeed;
        /** the Speed potion's modifier on movement speed, or null */
        Double speedPotion;
        int stage;
        int bx, by, bz, state;
        int chunkX, chunkZ;
        int[][] records;
        boolean groundUp, sky;
        int bitMap;
        int[] xs, zs, bitMaps;
        byte[] data;
        /** map_chunk_bulk read from the packet's fields: each column's data on its own (else in {@link #data}) */
        byte[][] columns;
        String message;
        int position;
        int flags;
        String team;
        int mode;
        String prefix, suffix;
        List<String> players;
        /** player_info: {uuid, name or null, gamemode or null} per entry */
        List<Object[]> info;
    }

    /** 1.8.9 clientbound play packet ids, by the name the proxy's library gives them. */
    static String nameOf(int id) {
        switch (id) {
            case 0x01: return "login";
            case 0x02: return "chat";
            case 0x04: return "entity_equipment";
            case 0x06: return "update_health";
            case 0x07: return "respawn";
            case 0x08: return "position";
            case 0x0B: return "animation";
            case 0x0C: return "named_entity_spawn";
            case 0x0E: return "spawn_entity";
            case 0x12: return "entity_velocity";
            case 0x13: return "entity_destroy";
            case 0x15: return "rel_entity_move";
            case 0x16: return "entity_look";
            case 0x17: return "entity_move_look";
            case 0x18: return "entity_teleport";
            case 0x19: return "entity_head_rotation";
            case 0x1A: return "entity_status";
            case 0x1C: return "entity_metadata";
            case 0x1D: return "entity_effect";
            case 0x20: return "update_attributes";
            case 0x21: return "map_chunk";
            case 0x22: return "multi_block_change";
            case 0x23: return "block_change";
            case 0x25: return "block_break_animation";
            case 0x26: return "map_chunk_bulk";
            case 0x27: return "explosion";
            case 0x38: return "player_info";
            case 0x3E: return "scoreboard_team";
            default: return null;
        }
    }

    /** The packet with this id, or null for one the checks don't use. Throws when it runs short. */
    static Pk parse(int id, byte[] b, int off, int len) { return parse(id, b, off, len, false); }

    /** {@code live}: a player spawn may end before its entity data (the game can't write it back). */
    static Pk parse(int id, byte[] b, int off, int len, boolean live) {
        String name = nameOf(id);
        if (name == null) return null;
        In in = new In(b, off, off + len);
        Pk p = new Pk();
        p.name = name;
        switch (id) {
            case 0x01:
                p.entityId = in.i32(); in.u8(); in.i8(); in.u8(); in.u8(); in.str(); in.bool();
                break;
            case 0x02:
                p.message = in.str(); p.position = in.i8();
                break;
            case 0x04:
                p.entityId = in.varint(); p.slot = in.i16();
                p.itemId = in.i16(); p.hasItem = true;
                if (p.itemId != -1) { in.i8(); p.itemDamage = in.i16(); in.nbt(); }
                break;
            case 0x06:
                p.health = in.f32(); in.varint(); in.f32();
                break;
            case 0x07:
                in.i32(); in.u8(); in.u8(); in.str();
                break;
            case 0x08:
                p.x = in.f64(); p.y = in.f64(); p.z = in.f64(); in.f32(); in.f32(); p.flags = in.i8();
                break;
            case 0x0B:
                p.entityId = in.varint(); p.animation = in.u8();
                break;
            case 0x0C:
                p.entityId = in.varint(); p.uuid = in.uuid();
                p.x = in.i32(); p.y = in.i32(); p.z = in.i32();
                p.yaw = in.i8(); p.pitch = in.i8(); p.currentItem = in.i16();
                if (!live || in.left() > 0) {
                    try {
                        in.metadata(p);
                    } catch (RuntimeException e) {
                        if (!live) throw e;
                    }
                }
                break;
            case 0x0E:
                p.entityId = in.varint(); p.type = in.i8();
                p.x = in.i32(); p.y = in.i32(); p.z = in.i32();
                p.pitch = in.i8(); p.yaw = in.i8();
                p.intField = in.i32();
                // (the game writes the speed only after a positive one)
                if (p.intField > 0) { p.vx = in.i16(); p.vy = in.i16(); p.vz = in.i16(); }
                break;
            case 0x12:
                p.entityId = in.varint(); p.vx = in.i16(); p.vy = in.i16(); p.vz = in.i16();
                break;
            case 0x13: {
                int n = in.varint();
                if (n < 0 || n > len) throw new IllegalStateException("bad count");
                p.ids = new int[n];
                for (int i = 0; i < n; i++) p.ids[i] = in.varint();
                break;
            }
            case 0x15:
                p.entityId = in.varint(); p.dX = in.i8(); p.dY = in.i8(); p.dZ = in.i8(); p.onGround = in.bool();
                break;
            case 0x16:
                p.entityId = in.varint(); p.yaw = in.i8(); p.pitch = in.i8(); p.onGround = in.bool();
                break;
            case 0x17:
                p.entityId = in.varint(); p.dX = in.i8(); p.dY = in.i8(); p.dZ = in.i8();
                p.yaw = in.i8(); p.pitch = in.i8(); p.onGround = in.bool();
                break;
            case 0x18:
                p.entityId = in.varint(); p.x = in.i32(); p.y = in.i32(); p.z = in.i32();
                p.yaw = in.i8(); p.pitch = in.i8(); p.onGround = in.bool();
                break;
            case 0x19:
                p.entityId = in.varint(); p.headYaw = in.i8();
                break;
            case 0x1A:
                p.entityId = in.i32(); p.status = in.i8();
                break;
            case 0x1C:
                p.entityId = in.varint(); in.metadata(p);
                break;
            case 0x1D:
                p.entityId = in.varint(); p.effectId = in.i8(); in.i8(); p.duration = in.varint(); in.bool();
                break;
            case 0x20: {
                p.entityId = in.varint();
                int n = in.i32();
                if (n < 0 || n > len) throw new IllegalStateException("bad count");
                for (int i = 0; i < n; i++) {
                    String key = in.str();
                    in.f64();
                    int m = in.varint();
                    if (m < 0 || m > len) throw new IllegalStateException("bad count");
                    boolean speed = key.equals("generic.movementSpeed");
                    // the proxy takes the first such property
                    boolean first = speed && !p.hasSpeed;
                    if (first) p.hasSpeed = true;
                    for (int j = 0; j < m; j++) {
                        String u = in.uuid();
                        double amount = in.f64();
                        in.i8();
                        if (first && p.speedPotion == null && u.startsWith("91aeaa56")) p.speedPotion = amount;
                    }
                }
                break;
            }
            case 0x21: {
                p.chunkX = in.i32(); p.chunkZ = in.i32(); p.groundUp = in.bool(); p.bitMap = in.u16();
                int n = in.varint();
                p.data = in.bytes(n);
                break;
            }
            case 0x22: {
                p.chunkX = in.i32(); p.chunkZ = in.i32();
                int n = in.varint();
                if (n < 0 || n > len) throw new IllegalStateException("bad count");
                p.records = new int[n][];
                for (int i = 0; i < n; i++) p.records[i] = new int[] {in.u8(), in.u8(), in.varint()};
                break;
            }
            case 0x23:
                in.pos(p); p.state = in.varint();
                break;
            case 0x25:
                p.entityId = in.varint(); in.pos(p); p.stage = in.i8();
                break;
            case 0x26: {
                p.sky = in.bool();
                int n = in.varint();
                if (n < 0 || n > len) throw new IllegalStateException("bad count");
                p.xs = new int[n]; p.zs = new int[n]; p.bitMaps = new int[n];
                for (int i = 0; i < n; i++) { p.xs[i] = in.i32(); p.zs[i] = in.i32(); p.bitMaps[i] = in.u16(); }
                p.data = in.bytes(in.left());
                break;
            }
            case 0x27: {
                p.x = in.f32(); p.y = in.f32(); p.z = in.f32(); in.f32();
                int n = in.i32();
                if (n < 0 || n > len) throw new IllegalStateException("bad count");
                in.bytes(n * 3);
                in.f32(); in.f32(); in.f32();
                break;
            }
            case 0x38: {
                int action = in.varint(), n = in.varint();
                if (n < 0 || n > len) throw new IllegalStateException("bad count");
                p.mode = action;
                p.info = new ArrayList<>();
                for (int i = 0; i < n; i++) {
                    String u = in.uuid();
                    String nm = null;
                    Integer gm = null;
                    if (action == 0) {
                        nm = in.str();
                        int props = in.varint();
                        if (props < 0 || props > len) throw new IllegalStateException("bad count");
                        for (int j = 0; j < props; j++) { in.str(); in.str(); if (in.bool()) in.str(); }
                    }
                    if (action == 0 || action == 1) gm = in.varint();
                    if (action == 0 || action == 2) in.varint();
                    if (action == 0 || action == 3) { if (in.bool()) in.str(); }
                    p.info.add(new Object[] {u, nm, gm});
                }
                break;
            }
            case 0x3E: {
                p.team = in.str(); p.mode = in.i8();
                if (p.mode == 0 || p.mode == 2) {
                    in.str(); p.prefix = in.str(); p.suffix = in.str(); in.i8(); in.str(); in.i8();
                }
                if (p.mode == 0 || p.mode == 3 || p.mode == 4) {
                    int n = in.varint();
                    if (n < 0 || n > len) throw new IllegalStateException("bad count");
                    p.players = new ArrayList<>();
                    for (int i = 0; i < n; i++) p.players.add(in.str());
                }
                break;
            }
            default:
                return null;
        }
        return p;
    }

    /** Your own packets: position (x, y, z) or a block place (flags = its face, 255 for none). */
    static Pk client(int id, byte[] b) {
        In in = new In(b, 0, b.length);
        Pk p = new Pk();
        switch (id) {
            case 4:
            case 6:
                p.name = "position";
                p.x = in.f64(); p.y = in.f64(); p.z = in.f64();
                return p;
            case 8:
                p.name = "block_place";
                in.pos(p); p.flags = in.u8();
                return p;
            default:
                return null;
        }
    }

    /** Reads big-endian values; running past the end throws. */
    static final class In {
        final byte[] b;
        int p;
        final int end;

        In(byte[] b, int off, int end) { this.b = b; this.p = off; this.end = end; }

        int left() { return end - p; }

        private void need(int n) { if (n < 0 || p + n > end) throw new IndexOutOfBoundsException("short packet"); }

        int u8() { need(1); return b[p++] & 0xff; }

        int i8() { need(1); return b[p++]; }

        boolean bool() { return u8() != 0; }

        int i16() { need(2); int v = (short) (((b[p] & 0xff) << 8) | (b[p + 1] & 0xff)); p += 2; return v; }

        int u16() { return i16() & 0xffff; }

        int i32() {
            need(4);
            int v = ((b[p] & 0xff) << 24) | ((b[p + 1] & 0xff) << 16) | ((b[p + 2] & 0xff) << 8) | (b[p + 3] & 0xff);
            p += 4;
            return v;
        }

        long i64() { return ((long) i32() << 32) | (i32() & 0xffffffffL); }

        float f32() { return Float.intBitsToFloat(i32()); }

        double f64() { return Double.longBitsToDouble(i64()); }

        int varint() {
            int v = 0;
            for (int i = 0; ; i++) {
                int c = u8();
                v |= (c & 0x7f) << (7 * i);
                if ((c & 0x80) == 0) return v;
                if (i >= 4) throw new IllegalStateException("varint too long");
            }
        }

        byte[] bytes(int n) {
            need(n);
            byte[] out = new byte[n];
            System.arraycopy(b, p, out, 0, n);
            p += n;
            return out;
        }

        String str() {
            int n = varint();
            need(n);
            String s = new String(b, p, n, StandardCharsets.UTF_8);
            p += n;
            return s;
        }

        /** A UUID as the proxy writes it: lower case with dashes. */
        String uuid() {
            long hi = i64(), lo = i64();
            String h = String.format("%016x%016x", hi, lo);
            return h.substring(0, 8) + "-" + h.substring(8, 12) + "-" + h.substring(12, 16) + "-" + h.substring(16, 20) + "-" + h.substring(20);
        }

        /** A block position (x 26 bits, y 12, z 26, all signed). */
        void pos(Pk p) {
            long v = i64();
            p.bx = (int) (v >> 38);
            p.by = (int) ((v << 26) >> 52);
            p.bz = (int) ((v << 38) >> 38);
        }

        /** Entity metadata (1.8): its count and entry 0's value. */
        void metadata(Pk pk) {
            int count = 0;
            Integer first = null;
            while (true) {
                int item = u8();
                if (item == 0x7f) break;
                int type = item >> 5, key = item & 0x1f;
                Integer val = null;
                switch (type) {
                    case 0: val = i8(); break;
                    case 1: i16(); break;
                    case 2: i32(); break;
                    case 3: f32(); break;
                    case 4: str(); break;
                    case 5: { int id = i16(); if (id != -1) { i8(); i16(); nbt(); } break; }
                    case 6: i32(); i32(); i32(); break;
                    case 7: f32(); f32(); f32(); break;
                    default: throw new IllegalStateException("bad metadata");
                }
                if (key == 0 && first == null && type == 0) first = val;
                else if (key == 0 && first == null) first = Integer.MIN_VALUE;
                count++;
            }
            pk.metaCount = count;
            pk.meta0 = first;
        }

        /** An item's optional NBT, skipped. */
        void nbt() {
            int t = i8();
            if (t == 0) return;
            skip(u16());
            tag(t, 0);
        }

        private void skip(int n) { need(n); p += n; }

        private void tag(int t, int depth) {
            if (depth > 512) throw new IllegalStateException("nbt too deep");
            switch (t) {
                case 1: skip(1); break;
                case 2: skip(2); break;
                case 3: skip(4); break;
                case 4: skip(8); break;
                case 5: skip(4); break;
                case 6: skip(8); break;
                case 7: { int n = i32(); skip(n); break; }
                case 8: skip(u16()); break;
                case 9: {
                    int et = i8(), n = i32();
                    if (n < 0 || n > left()) { if (n > 0) throw new IllegalStateException("bad nbt list"); n = 0; }
                    for (int i = 0; i < n; i++) tag(et, depth + 1);
                    break;
                }
                case 10:
                    while (true) {
                        int ct = i8();
                        if (ct == 0) break;
                        skip(u16());
                        tag(ct, depth + 1);
                    }
                    break;
                case 11: { int n = i32(); skip(n * 4); break; }
                default: throw new IllegalStateException("bad nbt tag");
            }
        }
    }
}
