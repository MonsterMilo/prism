package prism.builtin.stats;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import prism.api.PluginContext;
import prism.api.command.CommandException;
import prism.api.hud.Canvas;
import prism.api.hypixel.Party;
import prism.api.json.Json;
import prism.api.screen.Panel;

/** /player: a window with a player's Bed Wars stats, your party's, or a guild's top members this week. */
final class Lookup {
    private static final String[][] MODES = {{"Overall", ""}, {"Solo", "eight_one_"}, {"Doubles", "eight_two_"},
        {"Threes", "four_three_"}, {"Fours", "four_four_"}, {"4v4", "two_four_"}};
    private static final float SIZE = 8, SMALL = 7, ROW = 13;

    private final StatsPlugin stats;
    private final PluginContext ctx;

    Lookup(StatsPlugin stats) {
        this.stats = stats;
        this.ctx = stats.ctx();
        ctx.commands().register(prism.api.command.Command.builder("player").description("A player's, your party's or a guild's stats")
                .usage("<name> | party | guild [name]").executes(call -> {
                    if (call.args().isEmpty()) throw CommandException.usage();
                    if (stats.statsFrom() == null) throw new CommandException("Add your Hypixel key in Sources and keys first");
                    String first = call.arg(0);
                    if (first.equalsIgnoreCase("party")) party();
                    else if (first.equalsIgnoreCase("guild")) guild(call.args().size() > 1 ? call.arg(1) : me());
                    else player(first);
                }).build());
    }

    private String me() {
        prism.api.game.LocalPlayer p = ctx.game().player();
        return p == null ? "" : p.name();
    }

    // ------------------------------------------------------------------ one player

    private void player(String name) {
        Window w = new Window(name);
        ctx.screens().open(w);
        UUID[] found = new UUID[1];
        stats.accounts().find(name).thenCompose(id -> {
            if (id == null) throw new IllegalStateException(name + " isn't an account (nicked?)");
            found[0] = id;
            ctx.scheduler().runOnClientThread(() -> tags(w, id, name));
            return stats.fetch(id);
        }).whenComplete((l, t) -> {
            if (t != null || l == null || l.player == null) {
                w.fail(t != null ? cause(t) : l != null && l.failed ? "Couldn't get stats from Hypixel" + (l.why.isEmpty() ? "" : ": " + l.why) : name + " has never played on Hypixel");
                return;
            }
            Object p = l.player;
            UUID id = found[0];
            String shown = Json.str(p, "displayname");
            String rank = Ranks.prefix(p);
            Bedwars all = Bedwars.from(p, "");
            List<String[]> rows = new ArrayList<>();
            for (String[] m : MODES) {
                Bedwars b = Bedwars.from(p, m[1]);
                if (b.games == 0 && !m[1].isEmpty()) continue;
                rows.add(new String[] {"§f" + m[0], c(Stat.FKDR, b), c(Stat.WLR, b), c(Stat.BBLR, b), c(Stat.FINALS, b), c(Stat.WINS, b)});
            }
            w.show(shown == null ? name : shown, Collections.singletonList(Stat.STARS.cell(all, stats.coloured()) + " " + rank
                            + Ranks.nameColour(rank) + (shown == null ? name : shown)),
                    "Index " + String.format(Locale.ROOT, "%,d", Math.round(all.index())) + "  ·  " + String.format(Locale.ROOT, "%,d", all.games)
                            + " games  ·  Winstreak " + (all.winstreak < 0 ? "hidden" : all.winstreak),
                    new String[] {"Mode", "FKDR", "WLR", "BBLR", "Finals", "Wins"}, rows);
            extras(w, p, id);
        });
    }

    /** Their blacklist tags from Blacklist Tags (no line when it's off). Client thread. */
    private void tags(Window w, UUID id, String name) {
        prism.api.tags.TagsRequest ask = new prism.api.tags.TagsRequest(id, name);
        ctx.events().post(ask);
        if (!ask.taken()) return;
        w.tags = "§7Tags §8…";
        ask.answer().thenAccept(a -> w.tags = a.shown().isEmpty() ? "§7Tags §8none" : "§7Tags " + String.join("§7, ", a.shown()));
    }

    /** What the window shows already, so a tab column for it isn't repeated. */
    private static final java.util.Set<String> IN_WINDOW = new java.util.HashSet<>(java.util.Arrays.asList(
            Stat.STARS.label, Stat.FKDR.label, Stat.WLR.label, Stat.BBLR.label, Stat.FINALS.label, Stat.WINS.label,
            Stat.INDEX.label, Stat.GAMES.label, Stat.WINSTREAK.label));

    /**
     * The other Bed Wars tab columns you picked: a monthly row under the modes (any Monthly column), and
     * a line with the rest (guild, network level, KDR...). Guild and monthly fill in as they arrive.
     */
    private void extras(Window w, Object player, UUID id) {
        List<Columns.Col> more = new ArrayList<>();
        boolean month = false;
        for (String label : stats.bedwarsPicks()) {
            Columns.Col col = Columns.find(StatsPlugin.bedwarsCols(), label);
            if (col == null || IN_WINDOW.contains(label)) continue;
            if (col.monthly) month = true;
            else more.add(col);
        }
        if (id == null || (!month && more.isEmpty())) return;
        boolean wantMonth = month && stats.monthly().hasKey();
        String period = stats.period();
        Bedwars all = Bedwars.from(player, "");
        w.live(() -> {
            boolean colour = stats.coloured();
            Columns.View v = new Columns.View();
            v.player = player;
            v.bedwars = all;
            for (Columns.Col col : more) if (col.ping) {
                v.ping = stats.pings().of(id);
                stats.pings().flush();
            }
            StringBuilder out = new StringBuilder();
            for (Columns.Col col : more) {
                String cell;
                if (col.guild) {
                    Guilds.Guild g = stats.guilds().of(id);
                    cell = g == null ? "§8…" : g == Guilds.NONE ? "§8-" : "§" + (colour ? g.colour : '7') + g.name
                            + (g.tag.isEmpty() ? "" : " [" + g.tag + "]");
                } else cell = col.cell.of(v, colour);
                if (cell == null) continue;
                if (out.length() > 0) out.append("  §8·  ");
                out.append("§7").append(col.heading).append(' ').append(cell);
            }
            String[] row = null;
            if (wantMonth) {
                Map<String, Object> m = stats.monthly().of(id);
                String label = "§b" + period;
                if (m == null) {
                    stats.monthly().flush();
                    row = new String[] {label, "§8…", "§8…", "§8…", "§8…", "§8…"};
                } else if (m != Monthly.NO_KEY) {
                    Bedwars b = m == Monthly.UNKNOWN ? null : Monthly.stats(m, "");
                    String none = m == Monthly.UNKNOWN ? "§8?" : "§8-";
                    row = b == null ? new String[] {label, none, none, none, none, none}
                            : new String[] {label, c(Stat.FKDR, b), c(Stat.WLR, b), c(Stat.BBLR, b), c(Stat.FINALS, b), c(Stat.WINS, b)};
                }
            }
            return new Extra(out.length() == 0 ? null : out.toString(), row);
        });
    }

    /** A frame's extras: a line of tab columns, and the monthly row (either may be null). */
    private static final class Extra {
        final String line;
        final String[] row;

        Extra(String line, String[] row) {
            this.line = line;
            this.row = row;
        }
    }

    // ------------------------------------------------------------------ your party

    private void party() {
        Window w = new Window("Party");
        ctx.screens().open(w);
        ctx.hypixel().party().thenCompose(p -> {
            if (p == null || !p.inParty()) throw new IllegalStateException("You're not in a party");
            List<CompletableFuture<StatsPlugin.Looked>> asks = new ArrayList<>();
            List<UUID> ids = new ArrayList<>(p.members().keySet());
            for (UUID id : ids) asks.add(stats.fetch(id));
            return CompletableFuture.allOf(asks.toArray(new CompletableFuture[0])).thenApply(v -> {
                List<String[]> rows = new ArrayList<>();
                for (int i = 0; i < ids.size(); i++) rows.add(row(asks.get(i).join(), p.members().get(ids.get(i)) == Party.Role.LEADER ? " §6♔" : ""));
                return rows;
            });
        }).whenComplete((rows, t) -> {
            String why = t == null ? null : cause(t);
            if (why != null) w.fail(why.contains("not on Hypixel") ? "Only works on Hypixel" : why.contains("no answer") ? "Hypixel didn't answer" : why);
            else w.show("Party (" + rows.size() + ")", Collections.<String>emptyList(), null,
                    new String[] {"Player", "FKDR", "WLR", "Finals", "Wins"}, rows);
        });
    }

    /** A member's row: stars and name, FKDR, WLR, finals, wins. */
    private String[] row(StatsPlugin.Looked l, String mark) {
        if (l == null || l.player == null) return new String[] {"§8?" + mark, "§8-", "§8-", "§8-", "§8-"};
        Object p = l.player;
        Bedwars b = Bedwars.from(p, "");
        String rank = Ranks.prefix(p), name = Json.str(p, "displayname");
        return new String[] {Stat.STARS.cell(b, stats.coloured()) + " " + Ranks.nameColour(rank) + name + mark,
            c(Stat.FKDR, b), c(Stat.WLR, b), c(Stat.FINALS, b), c(Stat.WINS, b)};
    }

    // ------------------------------------------------------------------ a guild

    private void guild(String name) {
        Window w = new Window("Guild");
        ctx.screens().open(w);
        stats.accounts().find(name).thenCompose(id -> {
            if (id == null) throw new IllegalStateException(name + " isn't an account (nicked?)");
            return stats.hypixel().get("/v2/guild?player=" + id.toString().replace("-", ""));
        }).thenCompose(r -> {
            if (!r.ok()) throw new IllegalStateException(r.status() == 0 ? r.error() : "Hypixel answered " + r.status());
            Object g = Json.at(Json.parse(r.body()), "guild");
            if (!(g instanceof Map)) throw new IllegalStateException(name + " isn't in a guild");
            List<Object> members = new ArrayList<>();
            Object list = Json.at(g, "members");
            if (list instanceof List) members.addAll((List<?>) list);
            members.sort((a, b) -> Long.compare(week(b), week(a)));
            List<Object> top = members.subList(0, Math.min(10, members.size()));
            List<CompletableFuture<StatsPlugin.Looked>> asks = new ArrayList<>();
            for (Object m : top) {
                String u = Json.str(m, "uuid");
                asks.add(u == null || u.length() != 32 ? CompletableFuture.completedFuture((StatsPlugin.Looked) null)
                        : stats.fetch(new UUID(Long.parseUnsignedLong(u.substring(0, 16), 16), Long.parseUnsignedLong(u.substring(16), 16))));
            }
            return CompletableFuture.allOf(asks.toArray(new CompletableFuture[0])).thenApply(v -> {
                List<String[]> rows = new ArrayList<>();
                for (int i = 0; i < top.size(); i++) {
                    String[] r0 = row(asks.get(i).join(), "");
                    rows.add(new String[] {r0[0], "§e" + String.format(Locale.ROOT, "%,d", week(top.get(i))), r0[1], r0[2]});
                }
                String tag = Json.str(g, "tag");
                String title = Json.str(g, "name") + (tag == null || tag.isEmpty() ? "" : " [" + tag + "]");
                String line = "Level " + guildLevel(Json.num(g, "exp", 0).doubleValue()) + "  ·  " + members.size() + " members  ·  Top this week";
                w.show(title, Collections.<String>emptyList(), line, new String[] {"Player", "GEXP", "FKDR", "WLR"}, rows);
                return rows;
            });
        }).whenComplete((rows, t) -> {
            if (t != null) w.fail(cause(t));
        });
    }

    /** A member's guild experience over the last 7 days. */
    private static long week(Object member) {
        Object h = Json.at(member, "expHistory");
        long sum = 0;
        if (h instanceof Map) for (Object v : ((Map<?, ?>) h).values()) if (v instanceof Number) sum += ((Number) v).longValue();
        return sum;
    }

    private static final long[] GUILD_STEPS = {100000, 150000, 250000, 500000, 750000, 1000000, 1250000, 1500000, 2000000,
        2500000, 2500000, 2500000, 2500000, 2500000};

    static int guildLevel(double exp) {
        int level = 0;
        for (long step : GUILD_STEPS) {
            if (exp < step) return level;
            exp -= step;
            level++;
        }
        return level + (int) (exp / 3000000);
    }

    // ------------------------------------------------------------------ the window

    private String c(Stat s, Bedwars b) { return s.cell(b, stats.coloured()); }

    private static String cause(Throwable t) {
        while (t.getCause() != null && (t instanceof java.util.concurrent.CompletionException || t instanceof java.util.concurrent.ExecutionException)) t = t.getCause();
        return t.getMessage() == null ? t.toString() : t.getMessage();
    }

    /** What the window shows: "Looking up..." until the answer, then a head, a line and a table. */
    private static final class Window implements Panel {
        private volatile String title, error, line;
        /** Their blacklist tags, or null. */
        volatile String tags;
        private volatile List<String> head = Collections.emptyList();
        private volatile String[] columns;
        private volatile List<String[]> rows;
        private volatile java.util.function.Supplier<Extra> live;
        private Extra extra;
        private long extraAt;

        Window(String title) { this.title = title; }

        /** Extras worked out again a few times a second while the window is open. */
        void live(java.util.function.Supplier<Extra> live) { this.live = live; }

        void fail(String why) { error = why; }

        void show(String title, List<String> head, String line, String[] columns, List<String[]> rows) {
            this.title = title;
            this.head = head;
            this.line = line;
            this.columns = columns;
            this.rows = rows;
        }

        @Override public String title() { return title; }

        @Override
        public float draw(Canvas c, float width, float mouseX, float mouseY) {
            int text = c.palette().text(), muted = c.palette().muted();
            if (error != null) {
                c.text(c.fit(error, width, SIZE, false), 0, 0, SIZE, c.palette().bad(), false);
                String t = tags;
                if (t == null) return c.lineHeight(SIZE);
                float ty = c.lineHeight(SIZE) + 4;   // tags still matter without stats
                c.text(c.fit(t, width, SMALL, false), 0, ty, SMALL, muted, false);
                return ty + c.lineHeight(SMALL);
            }
            List<String[]> rs = rows;
            String[] cols = columns;
            if (rs == null || cols == null) {
                c.text("Looking up...", 0, 0, SIZE, muted, false);
                return c.lineHeight(SIZE);
            }
            java.util.function.Supplier<Extra> more = live;
            if (more != null) {
                long now = System.currentTimeMillis();
                if (extra == null || now - extraAt > 250) {
                    extra = more.get();
                    extraAt = now;
                }
                if (extra.row != null) {
                    rs = new ArrayList<>(rs);
                    rs.add(extra.row);
                }
            }
            String extraLine = more == null ? null : extra.line;
            float y = 0;
            for (String h : head) {
                c.text(c.fit(h, width, 10, true), 0, y, 10, text, true);
                y += c.lineHeight(10) + 3;
            }
            if (line != null) {
                c.text(c.fit(line, width, SMALL, false), 0, y, SMALL, muted, false);
                y += c.lineHeight(SMALL) + (extraLine == null ? 6 : 3);
            }
            String tagLine = tags;
            if (extraLine != null) {
                c.text(c.fit(extraLine, width, SMALL, false), 0, y, SMALL, muted, false);
                y += c.lineHeight(SMALL) + (tagLine == null ? 6 : 3);
            }
            if (tagLine != null) {
                if (line != null && extraLine == null) y -= 3;   // the line above left a gap for the table
                c.text(c.fit(tagLine, width, SMALL, false), 0, y, SMALL, muted, false);
                y += c.lineHeight(SMALL) + 6;
            }
            // the first column takes what's left; the others are right-aligned and as wide as their widest cell
            float[] w = new float[cols.length];
            for (int i = 1; i < cols.length; i++) {
                w[i] = c.textWidth(cols[i], SMALL, false);
                for (String[] r : rs) w[i] = Math.max(w[i], c.textWidth(r[i], SIZE, false));
            }
            float gap = 10, right = width;
            float[] x = new float[cols.length];
            for (int i = cols.length - 1; i >= 1; i--) {
                x[i] = right;
                right -= w[i] + gap;
            }
            c.text(cols[0], 0, y, SMALL, muted, false);
            for (int i = 1; i < cols.length; i++) c.text(cols[i], x[i] - c.textWidth(cols[i], SMALL, false), y, SMALL, muted, false);
            y += c.lineHeight(SMALL) + 3;
            c.rect(0, y - 2, width, c.pixel(), c.palette().border());
            for (int r = 0; r < rs.size(); r++) {
                String[] row = rs.get(r);
                if (r % 2 == 1) c.round(-4, y - 1, width + 8, ROW, 3, c.palette().light() ? 0x0A000000 : 0x0AFFFFFF);
                c.text(c.fit(row[0], right - 4, SIZE, false), 0, y + 1, SIZE, text, false);
                for (int i = 1; i < row.length; i++) c.text(row[i], x[i] - c.textWidth(row[i], SIZE, false), y + 1, SIZE, text, false);
                y += ROW;
            }
            if (rs.isEmpty()) {
                c.text("Nobody to show", 0, y, SIZE, muted, false);
                y += ROW;
            }
            return y;
        }
    }
}
