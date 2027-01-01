package prism.builtin.tags;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import prism.api.json.Json;
import prism.api.tab.TabIcon;

/**
 * One blacklist tag: who put it there, what kind, and how it shows (an icon in its colour) and
 * counts toward the sniper score. Each source's answer is read into these.
 */
final class Tag {
    final String source, type, icon, color, reason;
    /** The icon in tab: what the blacklist itself says, or else its kind's. */
    final TabIcon picture;
    /** Toward the sniper score (orange from 50, dark orange from 150). */
    final int points;
    /** Checked by the blacklist's people (not automatic, confirmed, verified). */
    final boolean checked;

    Tag(String source, String type, String icon, String color, int points, String reason, boolean checked, TabIcon picture) {
        this.picture = picture == null ? picture(source, type) : picture;
        this.source = source;
        this.type = type;
        this.icon = icon;
        this.color = color;
        this.points = points;
        this.reason = reason == null ? "" : reason;
        this.checked = checked;
    }

    /** Kinds of tag the blacklists share (by lowercase name, spaces as _): name, letters, their colour, points; icon in tab and its colour. */
    private static final Map<String, Object[]> KINDS = new HashMap<>();

    /** Each kind's icon in tab, by its name. */
    private static final Map<String, TabIcon> PICTURES = new HashMap<>();

    /** Tricklist's icons, by the kind's name; its other tags use their kind's. */
    private static final Map<String, TabIcon> TRICKLIST = new HashMap<>();

    static TabIcon picture(String source, String type) {
        TabIcon p = "Tricklist".equals(source) ? TRICKLIST.get(type) : null;
        if (p == null) p = PICTURES.get(type);
        return p != null ? p : TabIcon.of("help-circle", 0xAAAAAA);
    }

    private static void kind(String key, String name, String icon, String color, int points, String picture, int rgb) {
        TabIcon p = TabIcon.of(picture, rgb);
        KINDS.put(key, new Object[] {name, icon, color, points});
        PICTURES.putIfAbsent(name, p);
    }

    // the icons are Urchin's own for its tags (sniper, blatant, closet, confirmed, replays needed, caution, account); the others are ours
    static {
        kind("sniper", "Sniper", "S", "§c", 150, "alert-octagram", 0xFF0000);
        kind("hacker_or_sniper", "Hacker or Sniper", "HS", "§6", 150, "alert-circle", 0xFFA500);
        kind("possible_sniper", "Possible Sniper", "PS", "§e", 100, "alert-octagram-outline", 0xFF0000);
        kind("legit_sniper", "Legit Sniper", "LS", "§e", 100, "target-variant", 0xFF0000);
        kind("confirmed_cheater", "Confirmed Cheater", "CCC", "§5", 150, "alert-decagram-outline", 0xAA00AA);
        kind("blatant_cheater", "Blatant Cheater", "BC", "§6", 150, "alert-octagram", 0xFFA500);
        kind("closet_cheater", "Closet Cheater", "CC", "§6", 150, "alert-octagram-outline", 0xFFA500);
        kind("cheater", "Cheater", "CH", "§6", 150, "alert-octagram", 0xFFA500);
        kind("cheating", "Cheater", "CH", "§6", 150, "alert-octagram", 0xFFA500);
        kind("sniping", "Sniper", "S", "§c", 150, "alert-octagram", 0xFF0000);
        kind("boosting", "Booster", "BO", "§6", 100, "chevron-double-up", 0xFFA500);
        kind("booster", "Booster", "BO", "§6", 100, "chevron-double-up", 0xFFA500);
        kind("botting", "Botting", "BT", "§6", 100, "robot", 0xFFA500);
        kind("hacker", "Hacker", "H", "§6", 150, "alert-octagram", 0xFFA500);
        kind("risky", "Risky", "R", "§e", 70, "alert", 0xFFFF55);
        kind("replays_needed", "Replays Needed", "RN", "§7", 60, "archive-alert-outline", 0xAAAAAA);
        kind("caution", "Caution", "C", "§7", 60, "alert-rhombus-outline", 0xFFA500);
        kind("other", "Caution", "C", "§7", 60, "alert-rhombus-outline", 0xFFA500);
        kind("annoying", "Annoying", "A", "§7", 50, "alert-circle-outline", 0xAAAAAA);
        kind("info", "Info", "I", "§8", 0, "information", 0xAAAAAA);
        kind("account", "Account", "AC", "§8", 0, "account-alert", 0xFFA500);
        kind("boosted", "Boosted", "BO", "§6", 100, "chevron-double-up", 0xFFA500);   // Tricklist's names
        kind("botter", "Botter", "BT", "§6", 100, "robot", 0xFFA500);
        kind("suspicious", "Suspicious", "SU", "§e", 70, "account-question", 0xFFA500);
        // Tricklist draws its own (emoji on its Discord)
        TabIcon devil = TabIcon.of("emoticon-devil", 0x9D4444), up = TabIcon.of("account-arrow-up", 0xA87F46), robot = TabIcon.of("robot", 0x4760A7);
        TRICKLIST.put("Cheater", devil);
        TRICKLIST.put("Boosted", up);
        TRICKLIST.put("Booster", up);
        TRICKLIST.put("Annoying", TabIcon.of("emoticon-angry", 0x9D4444));
        TRICKLIST.put("Botter", robot);
        TRICKLIST.put("Botting", robot);
        TRICKLIST.put("Info", TabIcon.of("account-alert", 0x6A6A6A));
        TRICKLIST.put("Suspicious", TabIcon.of("account-question", 0x9E6B45));
    }

    /** A tag of a known kind (or its first letter in grey for one we don't know). Unchecked tags count half. */
    static Tag of(String source, String kind, String reason, boolean checked) { return of(source, kind, reason, checked, null); }

    /** The same with the icon the blacklist gave it (null: its kind's). */
    static Tag of(String source, String kind, String reason, boolean checked, TabIcon picture) {
        String key = kind == null ? "" : kind.trim().toLowerCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
        Object[] k = KINDS.get(key);
        if (k == null) {   // "Cheater/Risky": the strongest part
            for (String part : key.split("/")) {
                Object[] p = KINDS.get(part.trim());
                if (p != null && (k == null || (Integer) p[3] > (Integer) k[3])) k = p;
            }
        }
        if (k == null) {
            String name = kind == null || kind.isEmpty() ? "Tagged" : Character.toUpperCase(kind.charAt(0)) + kind.substring(1).replace('_', ' ');
            String icon = name.replaceAll("[^A-Za-z]", "");   // an icon from its first letter
            return new Tag(source, name, icon.isEmpty() ? "?" : icon.substring(0, 1).toUpperCase(Locale.ROOT), "§7", checked ? 60 : 30, reason, checked, picture);
        }
        int points = (Integer) k[3];
        return new Tag(source, (String) k[0], (String) k[1], (String) k[2], checked ? points : points / 2, reason, checked, picture);
    }

    /**
     * The icon a source's answer gives a tag ({@code icon: "mdi-..."}, or a Cubelify bubble's letter in
     * {@code text}) in its {@code color} (a number or "#rrggbb"); null when it gives none Prism can draw.
     */
    private static TabIcon given(Object tag) {
        String icon = Json.str(tag, "icon"), text = Json.str(tag, "text");
        if (icon == null || !icon.trim().matches("(?i)(mdi-)?[a-z0-9]+(-[a-z0-9]+)*")) {
            if (text == null || !text.trim().matches("[A-Za-z]")) return null;
            icon = "alpha-" + text.trim().toLowerCase(Locale.ROOT) + "-circle";
        }
        Object c = Json.at(tag, "color");
        int rgb;
        if (c instanceof Number) rgb = ((Number) c).intValue();
        else if (c instanceof String && ((String) c).trim().matches("#?[0-9a-fA-F]{6}")) rgb = Integer.parseInt(((String) c).trim().replace("#", ""), 16);
        else return null;
        return TabIcon.of(icon, rgb);
    }

    // ------------------------------------------------------------------ each source's answer

    static String plain(UUID id) { return id.toString().replace("-", ""); }

    private static UUID parse(String s) {
        if (s == null) return null;
        String h = s.replace("-", "");
        if (!h.matches("[0-9a-fA-F]{32}")) return null;
        return new UUID(Long.parseUnsignedLong(h.substring(0, 16), 16), Long.parseUnsignedLong(h.substring(16), 16));
    }

    /** Urchin, POST /v3/players: {"players": {uuid: [{tag_type, reason}]}}. */
    static Map<UUID, List<Tag>> urchin(Object body, List<UUID> asked) {
        Map<UUID, List<Tag>> out = empty(asked);
        Map<String, Object> players = Json.obj(body, "players");
        if (players == null) return out;
        for (Map.Entry<String, Object> e : players.entrySet()) {
            UUID id = parse(e.getKey());
            if (id == null || !(e.getValue() instanceof List)) continue;
            List<Tag> tags = new ArrayList<>();
            for (Object t : (List<?>) e.getValue()) {
                String type = Json.str(t, "tag_type");
                if (type == null) type = Json.str(t, "type");
                if (type != null) tags.add(of("Urchin", type, Json.str(t, "reason"), true));
            }
            out.put(id, tags);
        }
        return out;
    }

    /** Aurora, POST /v3/player/blacklist: {uuid: {blacklisted, data: {type, reason, added_by, display}}}. */
    static Map<UUID, List<Tag>> aurora(Object body, List<UUID> asked) {
        Map<UUID, List<Tag>> out = empty(asked);
        if (!(body instanceof Map)) return out;
        for (Map.Entry<?, ?> e : ((Map<?, ?>) body).entrySet()) {
            UUID id = parse(String.valueOf(e.getKey()));
            if (id == null) continue;
            List<Tag> tags = new ArrayList<>();
            if (Boolean.TRUE.equals(Json.at(e.getValue(), "blacklisted"))) {
                Object d = Json.at(e.getValue(), "data");
                Object list = Json.at(d, "tags");
                List<?> each = list instanceof List ? (List<?>) list : java.util.Collections.singletonList(d);
                for (Object t : each) {
                    String type = Json.str(t, "type");
                    if (type == null || type.equalsIgnoreCase("SAFELIST")) continue;
                    String by = Json.str(t, "added_by"), display = Json.str(t, "display");
                    boolean auto = Boolean.TRUE.equals(Json.at(t, "automatic")) || "system".equalsIgnoreCase(by)
                            || (display != null && display.toLowerCase(Locale.ROOT).contains("automatic"));
                    tags.add(of("Aurora", type, Json.str(t, "reason"), !auto));
                }
            }
            out.put(id, tags);
        }
        return out;
    }

    /** Tricklist's kinds by how they start: its docs don't list the exact names (Botter or Botting, Boosted or Booster...). */
    private static final String[][] TRICK_KINDS = {{"cheat", "cheater"}, {"boost", "boosted"}, {"annoy", "annoying"}, {"bot", "botter"},
            {"info", "info"}, {"sus", "suspicious"}};

    private static String trickKind(String type) {
        String t = type.trim().toLowerCase(Locale.ROOT);
        for (String[] k : TRICK_KINDS) if (t.startsWith(k[0]) && t.indexOf('/') < 0) return k[1];
        return type;
    }

    /** TrickAPI's Tricklist, GET /api/tricklist/view-tags?search=: [{mc_uuid, tag_type, reason, confirmed}]. */
    static Map<UUID, List<Tag>> tricklist(Object body, List<UUID> asked) {
        Map<UUID, List<Tag>> out = empty(asked);
        Object list = body instanceof List ? body : Json.at(body, "tags");
        if (!(list instanceof List)) return out;
        for (Object t : (List<?>) list) {
            UUID id = parse(Json.str(t, "mc_uuid"));
            String type = Json.str(t, "tag_type");
            if (type == null) type = Json.str(t, "type");
            if (id == null || type == null || !out.containsKey(id)) continue;
            Object c = Json.at(t, "confirmed");
            out.get(id).add(of("Tricklist", trickKind(type), Json.str(t, "reason"), Boolean.TRUE.equals(c) || Integer.valueOf(1).equals(c)
                    || (c instanceof Number && ((Number) c).intValue() == 1)));
        }
        return out;
    }

    /** Xadia, GET /v1/player/{uuid}: {tags: [{type, label, reason, verified, staff_added}]}. */
    static List<Tag> xadia(Object body) {
        List<Tag> tags = new ArrayList<>();
        Object list = Json.at(body, "tags");
        if (!(list instanceof List)) return tags;
        for (Object t : (List<?>) list) {
            String type = Json.str(t, "type");
            if (type == null) type = Json.str(t, "label");
            if (type == null) continue;
            boolean checked = Boolean.TRUE.equals(Json.at(t, "verified")) || Boolean.TRUE.equals(Json.at(t, "staff_added"));
            tags.add(of("Xadia", type, Json.str(t, "reason"), checked, given(t)));
        }
        return tags;
    }

    /** Zumo, GET /blacklist/tags/{uuid}: {tags: [{type, reason}]}, types like Urchin's. */
    static List<Tag> zumo(Object body) {
        List<Tag> tags = new ArrayList<>();
        Object list = Json.at(body, "tags");
        if (!(list instanceof List)) return tags;
        for (Object t : (List<?>) list) {
            String type = Json.str(t, "type");
            if (type != null) tags.add(of("Zumo", type, Json.str(t, "reason"), true));
        }
        return tags;
    }

    /** Aubrey, POST /api/blacklist/batch: {data: {uuid: null | {reason, comment}}}; reason is the kind (cheating, sniping...). */
    static Map<UUID, List<Tag>> aubrey(Object body, List<UUID> asked) {
        Map<UUID, List<Tag>> out = empty(asked);
        Map<String, Object> data = Json.obj(body, "data");
        if (data == null) return out;
        for (Map.Entry<String, Object> e : data.entrySet()) {
            UUID id = parse(e.getKey());
            if (id == null || !out.containsKey(id)) continue;
            String kind = Json.str(e.getValue(), "reason");
            if (kind != null) out.get(id).add(of("Aubrey", kind, Json.str(e.getValue(), "comment"), true));
        }
        return out;
    }

    /** Antisniper, GET /v2/blacklist?player=: {success, blacklisted}. Their own algorithm calls them a hacker or a sniper (unchecked). */
    static List<Tag> antisniper(Object body) {
        List<Tag> tags = new ArrayList<>();
        if (Boolean.TRUE.equals(Json.at(body, "blacklisted"))) tags.add(of("Antisniper", "hacker_or_sniper", "Flagged by Antisniper's algorithm", false));
        return tags;
    }

    /** Winstreak, GET /v1/player/blacklist/tags: {tags: [{tag: "sniper", type: "legit", reason}]}. */
    static List<Tag> winstreak(Object body) {
        List<Tag> tags = new ArrayList<>();
        Object list = Json.at(body, "tags");
        if (!(list instanceof List)) return tags;
        for (Object t : (List<?>) list) {
            String tag = Json.str(t, "tag"), type = Json.str(t, "type");
            if (tag == null) tag = type;
            if (tag == null) continue;
            String both = type == null || type.equalsIgnoreCase(tag) ? null : type + "_" + tag;   // legit + sniper: Legit Sniper
            String kind = both != null && KINDS.containsKey(both.toLowerCase(Locale.ROOT).replace(' ', '_')) ? both : tag;
            tags.add(of("Winstreak", kind, Json.str(t, "reason"), true));
        }
        return tags;
    }

    /** Tooltips of Cubelify tags that say a player is fine. */
    private static final java.util.regex.Pattern FINE =
            java.util.regex.Pattern.compile("(?i)(safe|safe ?list(ed)?|verified|clean|trusted|not (black)?listed|no tags|no data|not found)[.!]?");

    /** A Cubelify-style answer (Caramel): {tags: [{tooltip: "Sniper: reason" or "Sniper (Chance)", text}]}. */
    static List<Tag> cubelify(String source, Object body) {
        List<Tag> tags = new ArrayList<>();
        Object list = Json.at(body, "tags");
        if (!(list instanceof List)) return tags;
        for (Object t : (List<?>) list) {
            String tip = Json.str(t, "tooltip"), text = Json.str(t, "text");
            String line = tip != null && !tip.trim().isEmpty() ? tip.trim() : text == null ? "" : text.trim();
            if (line.isEmpty()) continue;
            int cut = line.length();
            for (String sep : new String[] {":", "(", " - ", "\n"}) {
                int i = line.indexOf(sep);
                if (i > 0 && i < cut) cut = i;
            }
            String kind = line.substring(0, cut).trim();
            if (FINE.matcher(kind).matches()) continue;
            String reason = line.substring(cut).replaceFirst("^[:(\\s-]+", "").replaceFirst("\\)$", "").trim();
            tags.add(of(source, kind, reason, true, given(t)));
        }
        return tags;
    }

    private static Map<UUID, List<Tag>> empty(List<UUID> asked) {
        Map<UUID, List<Tag>> out = new HashMap<>();
        for (UUID id : asked) out.put(id, new ArrayList<>());
        return out;
    }
}
