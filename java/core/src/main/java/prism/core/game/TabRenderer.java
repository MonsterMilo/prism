package prism.core.game;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import prism.api.Logger;
import prism.api.tab.TabIcon;
import prism.api.tab.TabRow;
import prism.core.menu.TabIcons;

/**
 * Draws the tab list the way the game does (header, faces, names, the scoreboard value, ping,
 * footer), with plugins' columns between the names and the ping, a row of their headings on top,
 * and players sorted within each team when a plugin asks. Follows GuiPlayerTabOverlay.renderPlayerlist
 * of 1.8.9 and calls the game's own pieces (its name, ping and score drawing), so names keep whatever
 * the server or the client put in them. Only used while a plugin changes something.
 * With a plugin's own rows ({@link Model#rows}) only those are drawn, in its order.
 */
public final class TabRenderer {
    /** What plugins added: column headings, cells and the sort. Read on the client thread. */
    public interface Model {
        /** The columns to draw, in order; empty draws nothing (the game's own tab list shows). */
        List<String> headings();

        /** Column {@code col}'s text for a player ({@code §} colours), or null. */
        String cell(int col, UUID player);

        /** Sort score within a team, higher first; NaN keeps the server's order. */
        double score(UUID player);

        /** Text after a player's name, or null. */
        String label(UUID player);

        /** Icons after a player's name and label; empty for none. */
        default List<TabIcon> icons(UUID player) { return java.util.Collections.emptyList(); }

        /** The shade plugins gave a player's row (ARGB), or 0. */
        int rowColor(UUID player);

        /** Whether any player has a label, icons or a row shade. */
        boolean labelled();

        /** Plugins' lines under the server's footer; empty for none. */
        default List<String> footer() { return new ArrayList<>(); }

        /** Plugins' lines under the server's header; empty for none. */
        default List<String> header() { return new ArrayList<>(); }

        /** Text at the left of the headings' row, or null. */
        default String title() { return null; }

        /** Whether a plugin hides some of the server's footer lines. */
        default boolean hidingFooter() { return false; }

        /** Whether this server footer line (plain text) is hidden. */
        default boolean hideFooter(String plain) { return false; }

        /** Whether a plugin hides some of the server's header lines. */
        default boolean hidingHeader() { return false; }

        /** Whether this server header line (plain text) is hidden. */
        default boolean hideHeader(String plain) { return false; }

        /** The rows a plugin shows instead of everyone, or null. */
        default List<TabRow> rows() { return null; }

        /** Whether players' heads show (where the game would draw them). */
        default boolean heads() { return true; }

        /** Whether the ping bars show. */
        default boolean ping() { return true; }

        /** The backgrounds' opacity in percent (100 is the game's). */
        default int opacity() { return 100; }

        /** Whether heads, ping or opacity differ from the game's. */
        default boolean styled() { return !heads() || !ping() || opacity() != 100; }
    }

    private static final int GAP = 6, ROW = 9;
    private static final int ICON_GAP = 3;   // from the name to its icons
    private static final int ROW_BACK = 553648127;   // the game's row shade (0x20FFFFFF)

    private final Mapped m;
    private final Supplier<Object> minecraft;
    private final Logger log;
    private boolean failed;
    private Method sortedCopy, profileName, profileId;
    private Object hat, cape, hearts;

    public TabRenderer(String mappings, ClassLoader loader, Supplier<Object> minecraft, Logger log) {
        this.m = new Mapped(mappings, loader);
        this.minecraft = minecraft;
        this.log = log;
    }

    /** Draws the tab list if the model has columns; false lets the game draw its own. */
    public boolean render(Object overlay, int width, Object scoreboard, Object objective, Model model) {
        if (failed) return false;
        List<String> heads = model.headings();
        List<TabRow> own = model.rows();
        if (own == null && heads.isEmpty() && !model.labelled() && model.footer().isEmpty() && model.header().isEmpty() && model.title() == null
                && !model.styled()
                && !hidesSomething(overlay, model)) return false;
        try {
            draw(overlay, width, scoreboard, objective, model, heads, own);
            return true;
        } catch (Throwable t) {
            failed = true;   // from now on the game's own tab list
            log.error("can't draw the tab list on this client; using the game's", t);
            return false;
        }
    }

    private static final class Row {
        /** The game's tab entry; null for a line of text or a player the server doesn't list now. */
        final Object info;
        final UUID id;
        final String name, shown, team;
        final boolean spectator;
        final double score;
        /** The tab objective's value for this player (Hypixel's health), or MIN_VALUE for none. */
        int points = Integer.MIN_VALUE;
        List<TabIcon> icons = java.util.Collections.emptyList();

        Row(Object info, UUID id, String name, String shown, String team, boolean spectator, double score) {
            this.info = info;
            this.id = id;
            this.name = name;
            this.shown = shown;
            this.team = team;
            this.spectator = spectator;
            this.score = score;
        }
    }

    private void draw(Object overlay, int width, Object scoreboard, Object objective, Model model, List<String> heads,
                      List<TabRow> own)
            throws Exception {
        Object mc = minecraft.get();
        Object fr = m.get("Minecraft#fontRendererObj", mc);
        Object net = m.get("EntityPlayerSP#sendQueue", m.get("Minecraft#thePlayer", mc));
        resolve();
        // the game's order (spectators last, then team, then name), then plugins' sort within each team
        Object ordering = m.getStatic("GuiPlayerTabOverlay#field_175252_a");
        List<?> sorted = (List<?>) sortedCopy.invoke(ordering, (Collection<?>) m.call("NetHandlerPlayClient#getPlayerInfoMap", net));
        List<Row> rows = new ArrayList<>();
        int nameW = 0, scoreW = 0, lineW = 0;
        java.util.Map<UUID, TabRow> wanted = null;
        java.util.Map<UUID, Row> found = new java.util.HashMap<>();
        if (own != null) {
            wanted = new java.util.HashMap<>();
            for (TabRow r : own) if (r.player() != null) wanted.put(r.player(), r);
        }
        boolean heartsShown = objective != null && m.call("ScoreObjective#getRenderType", objective) == hearts;
        boolean healthLike = true;   // every value fits a health (0 to 40): coloured by how much is left
        for (Object info : sorted) {
            Object profile = m.call("NetworkPlayerInfo#getGameProfile", info);
            String name = (String) profileName.invoke(profile);
            UUID id = (UUID) profileId.invoke(profile);
            TabRow want = wanted == null || id == null ? null : wanted.get(id);
            if (wanted != null && want == null) continue;
            String shown = want != null && want.text() != null ? want.text()
                    : (String) m.call("GuiPlayerTabOverlay#getPlayerName", overlay, info);
            String label = id == null ? null : model.label(id);
            if (label != null) shown = shown + "§r" + label;
            Object team = m.call("NetworkPlayerInfo#getPlayerTeam", info);
            String teamName = team == null ? "" : (String) m.call("ScorePlayerTeam#getRegisteredName", team);
            boolean spectator = gameTypeId(info) == 3;
            Row row = new Row(info, id, name, shown, teamName, spectator, id == null ? Double.NaN : model.score(id));
            rows.add(row);
            if (wanted != null) found.put(id, row);
            if (id != null) row.icons = model.icons(id);
            nameW = Math.max(nameW, width(fr, shown) + iconsWidth(row));
            if (objective != null && !heartsShown) {
                Object score = m.call("Scoreboard#getValueFromObjective", scoreboard, name, objective);
                row.points = (Integer) m.call("Score#getScorePoints", score);
                scoreW = Math.max(scoreW, width(fr, " " + row.points));
                if (row.points < 0 || row.points > 40) healthLike = false;
            }
        }
        if (own != null) {   // the plugin's rows, in its order
            rows = new ArrayList<>();
            for (TabRow r : own) {
                Row row = r.player() == null ? null : found.get(r.player());
                if (row == null) {
                    if (r.player() != null && r.text() == null) continue;
                    String label = r.player() == null ? null : model.label(r.player());
                    row = new Row(null, r.player(), "", label == null ? r.text() : r.text() + "§r" + label, "", false, Double.NaN);
                    if (r.player() == null) lineW = Math.max(lineW, width(fr, row.shown));
                    else {
                        row.icons = model.icons(r.player());
                        nameW = Math.max(nameW, width(fr, row.shown) + iconsWidth(row));
                    }
                }
                rows.add(row);
            }
        } else rows.sort(Comparator.<Row, Boolean>comparing(r -> r.spectator).thenComparing(r -> r.team)
                .thenComparing(r -> Double.isNaN(r.score) ? Double.POSITIVE_INFINITY : -r.score, Comparator.nullsFirst(Comparator.naturalOrder())));
        // a stable sort: ties keep the game's own order (by name)
        if (rows.size() > 80) rows = new ArrayList<>(rows.subList(0, 80));

        // columns: each as wide as its widest text
        int cols = heads.size();
        int[] colW = new int[cols];
        String[][] cells = new String[rows.size()][cols];
        for (int c = 0; c < cols; c++) colW[c] = width(fr, heads.get(c));
        for (int r = 0; r < rows.size(); r++) {
            UUID id = rows.get(r).id;
            for (int c = 0; c < cols; c++) {
                String s = id == null ? null : model.cell(c, id);
                cells[r][c] = s;
                if (s != null) colW[c] = Math.max(colW[c], width(fr, s));
            }
        }
        int extra = 0;
        for (int w : colW) extra += w + GAP;

        // the game's grid: at most 20 rows per column of players
        int count = rows.size(), perCol = count, gridCols = 1;
        while (perCol > 20) perCol = (count + ++gridCols - 1) / gridCols;
        boolean faces = model.heads() && ((Boolean) m.call("Minecraft#isIntegratedServerRunning", mc)
                || (Boolean) m.call("NetworkManager#getIsencrypted", m.call("NetHandlerPlayClient#getNetworkManager", m.call("Minecraft#getNetHandler", mc))));
        boolean ping = model.ping();
        String title = model.title();
        if (title != null) nameW = Math.max(nameW, width(fr, title) - (faces ? 9 : 0));
        int box = fade(Integer.MIN_VALUE, model.opacity()), rowBack = fade(ROW_BACK, model.opacity());
        int scoreSpace = objective == null ? 0 : heartsShown ? 90 : scoreW;
        int wide = Math.max((faces ? 9 : 0) + nameW + extra + scoreSpace + (ping ? 13 : 2), lineW + 2);
        int cellW = Math.min(gridCols * wide, width - 50) / gridCols;
        int left = width / 2 - (cellW * gridCols + (gridCols - 1) * 5) / 2;
        int y = 10;
        int boxW = cellW * gridCols + (gridCols - 1) * 5;
        int fontH = (Integer) m.get("FontRenderer#FONT_HEIGHT", fr);
        List<String> header = serverLines(fr, m.get("GuiPlayerTabOverlay#header", overlay), width - 50, model.hidingHeader() ? model::hideHeader : null);
        List<String> footer = serverLines(fr, m.get("GuiPlayerTabOverlay#footer", overlay), width - 50, model.hidingFooter() ? model::hideFooter : null);
        for (String line : model.header()) header.addAll(wrap(fr, line, width - 50));
        for (String line : model.footer()) footer.addAll(wrap(fr, line, width - 50));
        for (String s : header) boxW = Math.max(boxW, width(fr, s));
        for (String s : footer) boxW = Math.max(boxW, width(fr, s));

        if (!header.isEmpty()) {
            rectIf(width / 2 - boxW / 2 - 1, y - 1, width / 2 + boxW / 2 + 1, y + header.size() * fontH, box);
            for (String s : header) {
                text(fr, s, width / 2 - width(fr, s) / 2, y, -1);
                y += fontH;
            }
            y++;
        }
        // one more row on top for the headings and the title (none when only labels changed the tab)
        int headRows = cols > 0 || title != null ? 1 : 0;
        rectIf(width / 2 - boxW / 2 - 1, y - 1, width / 2 + boxW / 2 + 1, y + (perCol + headRows) * ROW, box);
        if (title != null) text(fr, title, left, y, -1);
        for (int g = 0; g < gridCols; g++) {
            int x = left + g * (cellW + 5) + (faces ? 9 : 0) + nameW + GAP;
            for (int c = 0; c < cols; c++) {
                String h = "§7" + heads.get(c);
                text(fr, h, x + colW[c] - width(fr, h), y, -1);
                x += colW[c] + GAP;
            }
        }
        int top = y + headRows * ROW;
        List<TabIcons.Spot> icons = new ArrayList<>();   // drawn last, all at once
        for (int i = 0; i < perCol * gridCols; i++) {
            int g = i / perCol, inCol = i % perCol;
            int x = left + g * cellW + g * 5;
            int ry = top + inCol * ROW;
            rectIf(x, ry, x + cellW, ry + 8, rowBack);
            int shade = i < count && rows.get(i).id != null ? model.rowColor(rows.get(i).id) : 0;
            if (shade != 0) rect(x, ry, x + cellW, ry + 8, shade);
            m.callStatic("GlStateManager#color(FFFF)V", 1f, 1f, 1f, 1f);
            m.callStatic("GlStateManager#enableAlpha");
            m.callStatic("GlStateManager#enableBlend");
            m.callStatic("GlStateManager#tryBlendFuncSeparate", 770, 771, 1, 0);
            if (i >= count) continue;
            Row row = rows.get(i);
            if (row.id == null && row.info == null) {   // a line of text
                text(fr, row.shown, x, ry, -1);
                continue;
            }
            int rowLeft = x;
            if (faces) {
                if (row.info != null) face(mc, row, x, ry);
                x += 9;
            }
            if (row.spectator) text(fr, "§o" + row.shown, x, ry, -1862270977);
            else text(fr, row.shown, x, ry, -1);
            if (!row.icons.isEmpty()) {
                int ix = x + width(fr, row.shown) + ICON_GAP;
                for (TabIcon icon : row.icons) {
                    icons.add(new TabIcons.Spot(icon, ix, ry, row.spectator ? 0.57f : 1f));
                    ix += TabIcons.STEP;
                }
            }
            int cx = x + nameW + GAP;
            for (int c = 0; c < cols; c++) {
                String s = cells[i][c];
                if (s != null && !s.isEmpty()) text(fr, s, cx + colW[c] - width(fr, s), ry, -1);
                cx += colW[c] + GAP;
            }
            if (objective != null && !row.spectator && row.info != null) {
                int from = x + nameW + extra + 1, to = from + scoreSpace;
                if (to - from > 5) {
                    if (healthLike && row.points != Integer.MIN_VALUE) {
                        String s = health(row.points) + row.points;
                        text(fr, s, to - width(fr, s), ry, -1);
                    } else {
                        m.call("GuiPlayerTabOverlay#drawScoreboardValues", overlay, objective, ry, row.name, from, to, row.info);
                    }
                }
            }
            if (ping && row.info != null) m.call("GuiPlayerTabOverlay#drawPing", overlay, cellW, rowLeft, ry, row.info);
        }
        TabIcons.draw(icons, width);
        if (!footer.isEmpty()) {
            y = top + perCol * ROW + 1;
            rectIf(width / 2 - boxW / 2 - 1, y - 1, width / 2 + boxW / 2 + 1, y + footer.size() * fontH, box);
            for (String s : footer) {
                text(fr, s, width / 2 - width(fr, s) / 2, y, -1);
                y += fontH;
            }
        }
    }

    private static int iconsWidth(Row row) {
        return row.icons.isEmpty() ? 0 : ICON_GAP + row.icons.size() * TabIcons.STEP;
    }

    /** {@code argb} with its alpha scaled to {@code percent} (0 to 100); fully clear draws nothing. */
    static int fade(int argb, int percent) {
        if (percent >= 100) return argb;
        int a = (argb >>> 24) * Math.max(0, percent) / 100;
        return (a << 24) | (argb & 0xFFFFFF);
    }

    private void rectIf(int x1, int y1, int x2, int y2, int color) {
        if ((color >>> 24) != 0) rect(x1, y1, x2, y2, color);
    }

    /** The player's face (and hat layer), upside down for Dinnerbone and Grumm, like the game. */
    private void face(Object mc, Row row, int x, int y) throws Exception {
        Object world = m.get("Minecraft#theWorld", mc);
        Object player = world == null || row.id == null ? null : m.call("World#getPlayerEntityByUUID", world, row.id);
        boolean flip = player != null && (Boolean) m.call("EntityPlayer#isWearing", player, cape)
                && ("Dinnerbone".equals(row.name) || "Grumm".equals(row.name));
        m.call("TextureManager#bindTexture", m.call("Minecraft#getTextureManager", mc), m.call("NetworkPlayerInfo#getLocationSkin", row.info));
        int v = 8 + (flip ? 8 : 0), h = 8 * (flip ? -1 : 1);
        m.callStatic("Gui#drawScaledCustomSizeModalRect", x, y, 8f, (float) v, 8, h, 8, 8, 64f, 64f);
        if (player != null && (Boolean) m.call("EntityPlayer#isWearing", player, hat)) {
            m.callStatic("Gui#drawScaledCustomSizeModalRect", x, y, 40f, (float) v, 8, h, 8, 8, 64f, 64f);
        }
    }

    private int gameTypeId(Object info) {
        Object type = m.call("NetworkPlayerInfo#getGameType", info);
        return type == null ? -1 : (Integer) m.call("WorldSettings.GameType#getID", type);
    }

    @SuppressWarnings("unchecked")
    private List<String> lines(Object fr, Object component, int max) {
        if (component == null) return new ArrayList<>();
        String text = (String) m.call("IChatComponent#getFormattedText", component);
        return (List<String>) m.call("FontRenderer#listFormattedStringToWidth", fr, text, max);
    }

    /** Whether a plugin hides one of the server's header or footer lines that's there now. */
    private boolean hidesSomething(Object overlay, Model model) {
        return (model.hidingHeader() && hides(overlay, "GuiPlayerTabOverlay#header", model::hideHeader))
                || (model.hidingFooter() && hides(overlay, "GuiPlayerTabOverlay#footer", model::hideFooter));
    }

    private boolean hides(Object overlay, String field, java.util.function.Predicate<String> hidden) {
        try {
            Object component = m.get(field, overlay);
            if (component == null) return false;
            String text = (String) m.call("IChatComponent#getFormattedText", component);
            for (String line : text.split("\n")) if (hidden.test(line.replaceAll("\u00A7.", "").trim())) return true;
        } catch (RuntimeException e) {
            if (!toldHideFailed) {
                toldHideFailed = true;
                log.warn("can't read the tab list's header or footer: " + e);
            }
        }
        return false;
    }

    private boolean toldHideFailed;

    /** The server's header or footer, less the lines {@code hidden} says yes to (null: none), each wrapped to {@code max}. */
    private List<String> serverLines(Object fr, Object component, int max, java.util.function.Predicate<String> hidden) {
        if (component == null) return new ArrayList<>();
        if (hidden == null) return new ArrayList<>(lines(fr, component, max));
        String text = (String) m.call("IChatComponent#getFormattedText", component);
        List<String> out = new ArrayList<>();
        String carry = "";   // colours from the lines before, which the next line goes on with
        boolean hid = false;
        for (String line : text.split("\n", -1)) {
            String plain = line.replaceAll("\u00A7.", "").trim();
            String shown = carry + line;
            carry = lastColours(shown);
            if (!plain.isEmpty() && hidden.test(plain)) {
                hid = true;
                continue;
            }
            out.addAll(wrap(fr, shown, max));
        }
        if (hid) {   // the blank lines that spaced out what's gone go too
            while (!out.isEmpty() && blank(out.get(0))) out.remove(0);
            while (!out.isEmpty() && blank(out.get(out.size() - 1))) out.remove(out.size() - 1);
        }
        return out;
    }

    private static boolean blank(String line) { return line.replaceAll("\u00A7.", "").trim().isEmpty(); }

    /** The colour and style codes still in effect at the end of {@code s}. */
    private static String lastColours(String s) {
        StringBuilder codes = new StringBuilder();
        for (int i = 0; i + 1 < s.length(); i++) {
            if (s.charAt(i) != '\u00A7') continue;
            char c = Character.toLowerCase(s.charAt(i + 1));
            if ((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || c == 'r') codes.setLength(0);
            if (c != 'r') codes.append('\u00A7').append(c);
            i++;
        }
        return codes.toString();
    }

    @SuppressWarnings("unchecked")
    private List<String> wrap(Object fr, String text, int max) {
        if (text.isEmpty()) {
            List<String> blank = new ArrayList<>();
            blank.add("");
            return blank;
        }
        return (List<String>) m.call("FontRenderer#listFormattedStringToWidth", fr, text, max);
    }

    /** A health's colour: green, then yellow from 13, red from 6 (of 20). */
    static String health(int hp) { return hp > 12 ? "§a" : hp > 5 ? "§e" : "§c"; }

    private int width(Object fr, String s) {
        return (Integer) m.call("FontRenderer#getStringWidth", fr, s);
    }

    private void text(Object fr, String s, int x, int y, int color) {
        m.call("FontRenderer#drawStringWithShadow", fr, s, (float) x, (float) y, color);
    }

    private void rect(int x1, int y1, int x2, int y2, int color) {
        m.callStatic("Gui#drawRect", x1, y1, x2, y2, color);
    }

    private void resolve() throws Exception {
        if (sortedCopy != null) return;
        Object ordering = m.getStatic("GuiPlayerTabOverlay#field_175252_a");
        sortedCopy = ordering.getClass().getMethod("sortedCopy", Iterable.class);
        sortedCopy.setAccessible(true);
        Class<?> profile = m.cls("NetworkPlayerInfo").getClassLoader().loadClass("com.mojang.authlib.GameProfile");
        profileName = profile.getMethod("getName");
        profileId = profile.getMethod("getId");
        Object[] parts = m.cls("EnumPlayerModelParts").getEnumConstants();
        cape = parts[0];   // CAPE, JACKET, LEFT_SLEEVE, RIGHT_SLEEVE, LEFT_PANTS_LEG, RIGHT_PANTS_LEG, HAT
        hat = parts[6];
        Object[] types = m.method("ScoreObjective#getRenderType").getReturnType().getEnumConstants();
        hearts = types[1];   // INTEGER, HEARTS
    }
}
