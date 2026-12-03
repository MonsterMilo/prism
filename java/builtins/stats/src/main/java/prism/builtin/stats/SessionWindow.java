package prism.builtin.stats;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import prism.api.PluginContext;
import prism.api.command.CommandException;
import prism.api.hud.Canvas;
import prism.api.screen.Panel;

/** /session: this session's Bed Wars and Duels games in a window, with a graph for each. /session reset starts over. */
final class SessionWindow implements Panel {
    private static final float SIZE = 8, SMALL = 7, BIG = 12, GAP = 6, TILE_H = 40, GRAPH_H = 60;
    private final Session session;
    private float resetX, resetY, resetW, resetH;

    static void register(PluginContext ctx, Session session) {
        ctx.commands().register(prism.api.command.Command.builder("session").description("Your games this session, with graphs")
                .usage("[reset]").executes(call -> {
                    if (!call.args().isEmpty()) {
                        if (!call.arg(0).equalsIgnoreCase("reset")) throw new CommandException("Usage: §e/session §cor §e/session reset");
                        session.reset();
                        call.reply("Session reset");
                        return;
                    }
                    ctx.screens().open(new SessionWindow(session));
                }).build());
    }

    SessionWindow(Session session) { this.session = session; }

    @Override public String title() { return "Session"; }

    @Override public float width() { return 300; }

    @Override
    public float draw(Canvas c, float width, float mouseX, float mouseY) {
        int text = c.palette().text(), muted = c.palette().muted();
        List<Session.Game> all = session.games();
        long started = session.started();
        String since = started == 0 ? "Not started yet"
                : "Since " + new java.text.SimpleDateFormat("h:mm a", Locale.ROOT).format(new java.util.Date(started))
                + "  ·  " + duration(System.currentTimeMillis() - started);
        c.text(since, 0, 2, SMALL, muted, false);
        // Reset, top right
        resetW = c.textWidth("Reset", SMALL, true) + 12;
        resetH = 12;
        resetX = width - resetW;
        resetY = 0;
        boolean hover = mouseX >= resetX && mouseX < resetX + resetW && mouseY >= resetY && mouseY < resetY + resetH;
        c.round(resetX, resetY, resetW, resetH, 4, hover ? c.palette().accent() : c.palette().light() ? 0x14000000 : 0x18FFFFFF);
        c.text("Reset", resetX + 6, resetY + (resetH - c.lineHeight(SMALL)) / 2, SMALL, hover ? c.palette().accentText() : text, true);
        float y = resetH + 8;

        List<Session.Game> bw = new ArrayList<>(), duels = new ArrayList<>();
        for (Session.Game g : all) (g.kind.equals("duels") ? duels : bw).add(g);
        if (bw.isEmpty() && duels.isEmpty()) {
            c.text("No Bed Wars or Duels games yet this session.", 0, y, SIZE, muted, false);
            return y + c.lineHeight(SIZE);
        }
        if (!bw.isEmpty()) y = bedwars(c, bw, width, y) + 10;
        if (!duels.isEmpty()) y = duels(c, duels, width, y) + 10;
        return y - 10;
    }

    private float bedwars(Canvas c, List<Session.Game> games, float width, float y) {
        int wins = 0, losses = 0, finals = 0, fd = 0, kills = 0, deaths = 0, beds = 0, lost = 0;
        float[] fkdr = new float[games.size()];
        boolean[] won = new boolean[games.size()];
        for (int i = 0; i < games.size(); i++) {
            Session.Game g = games.get(i);
            if (g.won()) wins++;
            else losses++;
            finals += g.finals;
            fd += g.finalDeaths;
            kills += g.kills;
            deaths += g.deaths;
            beds += g.beds;
            lost += g.bedsLost;
            fkdr[i] = (float) ratio(finals, fd);
            won[i] = g.won();
        }
        y = heading(c, "Bed Wars", games.size(), y);
        String[][] tiles = {
            {"WLR", two(ratio(wins, losses)), wins + " W  /  " + losses + " L"},
            {"FKDR", two(ratio(finals, fd)), finals + "  /  " + fd},
            {"KDR", two(ratio(kills, deaths)), kills + "  /  " + deaths},
            {"Beds", String.valueOf(beds), lost + " lost"}};
        y = tiles(c, tiles, width, y) + GAP;
        return graph(c, fkdr, won, "FKDR after each game", width, y);
    }

    private float duels(Canvas c, List<Session.Game> games, float width, float y) {
        int wins = 0, losses = 0, kills = 0, deaths = 0, streak = 0, best = 0;
        float[] wlr = new float[games.size()];
        boolean[] won = new boolean[games.size()];
        for (int i = 0; i < games.size(); i++) {
            Session.Game g = games.get(i);
            if (g.won()) {
                wins++;
                best = Math.max(best, ++streak);
            } else {
                losses++;
                streak = 0;
            }
            kills += g.kills;
            deaths += g.deaths;
            wlr[i] = (float) ratio(wins, losses);
            won[i] = g.won();
        }
        y = heading(c, "Duels", games.size(), y);
        String[][] tiles = {
            {"WLR", two(ratio(wins, losses)), wins + " W  /  " + losses + " L"},
            {"KDR", two(ratio(kills, deaths)), kills + "  /  " + deaths},
            {"Streak", String.valueOf(streak), "now"},
            {"Best streak", String.valueOf(best), "this session"}};
        y = tiles(c, tiles, width, y) + GAP;
        return graph(c, wlr, won, "WLR after each game", width, y);
    }

    private float heading(Canvas c, String name, int games, float y) {
        String t = name.toUpperCase(Locale.ROOT);
        float w = c.text(t, 0, y, SMALL, c.palette().muted(), true);
        c.text("  ·  " + games + (games == 1 ? " game" : " games"), w, y, SMALL, c.palette().faint(), false);
        return y + c.lineHeight(SMALL) + 4;
    }

    private float tiles(Canvas c, String[][] tiles, float width, float y) {
        float w = (width - GAP * (tiles.length - 1)) / tiles.length;
        int fill = c.palette().light() ? 0x0C000000 : 0x10FFFFFF;
        for (int i = 0; i < tiles.length; i++) {
            float x = i * (w + GAP);
            c.round(x, y, w, TILE_H, 5, fill);
            c.text(c.fit(tiles[i][0], w - 10, SMALL, false), x + 6, y + 4, SMALL, c.palette().muted(), false);
            c.text(tiles[i][1], x + 6, y + 4 + c.lineHeight(SMALL), BIG, c.palette().text(), true);
            c.text(c.fit(tiles[i][2], w - 10, SMALL, false), x + 6, y + TILE_H - c.lineHeight(SMALL) - 3, SMALL, c.palette().faint(), false);
        }
        return y + TILE_H;
    }

    /** The ratio after each game as a line over a soft fill; a dot per game, green for a win, red for a loss. */
    private float graph(Canvas c, float[] v, boolean[] won, String caption, float width, float y) {
        int fill = c.palette().light() ? 0x0C000000 : 0x10FFFFFF;
        c.round(0, y, width, GRAPH_H, 5, fill);
        float max = 0;
        for (float f : v) max = Math.max(max, f);
        max = niceMax(max);
        float left = 22, right = width - 8, top = y + 8, bottom = y + GRAPH_H - 10;
        int faint = c.palette().faint();
        // scale: the top value and 0, with a hairline at each
        c.text(two(max), 4, top - c.lineHeight(SMALL) / 2, SMALL, faint, false);
        c.text("0", 4, bottom - c.lineHeight(SMALL) / 2, SMALL, faint, false);
        c.rect(left, top, right - left, c.pixel(), c.palette().light() ? 0x14000000 : 0x14FFFFFF);
        c.rect(left, bottom, right - left, c.pixel(), c.palette().light() ? 0x22000000 : 0x22FFFFFF);
        int n = v.length;
        float[] xs = new float[n], ys = new float[n];
        for (int i = 0; i < n; i++) {
            xs[i] = n == 1 ? (left + right) / 2 : left + 4 + (right - left - 8) * i / (n - 1f);
            ys[i] = bottom - (bottom - top) * (max == 0 ? 0 : v[i] / max);
        }
        int accent = c.palette().accent();
        if (n > 1) {
            c.area(xs, ys, bottom, (accent & 0xFFFFFF) | 0x55000000, accent & 0xFFFFFF);
            c.line(xs, ys, 1.4f, accent);
        }
        float r = n > 40 ? 1.2f : 2;
        for (int i = 0; i < n; i++) c.round(xs[i] - r, ys[i] - r, r * 2, r * 2, r, won[i] ? c.palette().good() : c.palette().bad());
        c.text(caption, 0, y + GRAPH_H + 3, SMALL, c.palette().muted(), false);
        return y + GRAPH_H + 3 + c.lineHeight(SMALL);
    }

    @Override
    public void click(float x, float y, int button) {
        if (button == 0 && x >= resetX && x < resetX + resetW && y >= resetY && y < resetY + resetH) session.reset();
    }

    /** A round number at or above the highest value, so the scale reads well (1, 2, 3, 5, 10...). */
    static float niceMax(float v) {
        if (v <= 1) return 1;
        float[] steps = {1, 1.5f, 2, 3, 5, 7.5f, 10};
        float p = (float) Math.pow(10, Math.floor(Math.log10(v)));
        for (float s : steps) if (v <= s * p) return s * p;
        return 10 * p;
    }

    static double ratio(long a, long b) { return b == 0 ? a : (double) a / b; }

    private static String two(double v) { return String.format(Locale.ROOT, "%.2f", v); }

    static String duration(long ms) {
        long m = ms / 60_000;
        return m < 60 ? m + "m" : (m / 60) + "h " + (m % 60) + "m";
    }
}
