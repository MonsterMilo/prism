package prism.builtin.anticheat;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

import prism.api.PluginContext;
import prism.api.chat.Button;
import prism.api.event.PacketSendEvent;
import prism.api.event.TickEvent;
import prism.api.game.Item;
import prism.api.game.LocalPlayer;
import prism.api.screen.ServerMenu;

/**
 * The [WDR] button on a flag: sends {@code /wdr <name> cheating} and clicks Submit Report in the
 * menu Hypixel opens for it, kept off the screen. Ported from the proxy's auto report.
 *
 * <p>Clicking a menu while you move, turn or fight is what an inventory-move cheat does (Hypixel sent
 * Milo to Limbo for "Bad client inventory move." on 2026-11-22, a click mid-fight). So the /wdr goes
 * only once you've been still for a second (no moving, turning, hitting, placing or switching items),
 * the click waits until the menu has loaded and you're still the whole time, and moving while it's
 * open closes it unclicked (and it's tried again the next time you're still).
 *
 * <p>Live games only, once per player per game. Everything here runs on the client thread, except
 * {@link #acted} (the network thread), which only notes the time.
 */
final class Reporter {
    private static final long STILL_MS = 1000, GAP_MS = 4000, MENU_WAIT_MS = 3000, SETTLE_MS = 250, NO_SUBMIT_MS = 3000, CLOSE_MS = 1500;
    private static final int CLICK_MIN_MS = 450, CLICK_MAX_MS = 750, TRIES = 3;
    private static final Pattern NAME = Pattern.compile("\\w{1,16}");
    private static final Pattern TITLE = Pattern.compile("cheat|hack|report", Pattern.CASE_INSENSITIVE);
    private static final Pattern SUBMIT = Pattern.compile("submit report", Pattern.CASE_INSENSITIVE);
    /** What you send while playing (not moving): hitting, digging, placing, switching items, swinging. */
    private static final Set<String> ACTIONS = new HashSet<>(java.util.Arrays.asList(
            "C02PacketUseEntity", "C07PacketPlayerDigging", "C08PacketPlayerBlockPlacement", "C09PacketHeldItemChange", "C0APacketAnimation"));

    private static final class Job {
        final String name;
        int tries;
        long sentAt, openedAt, clickAt, clickedAt;
        ServerMenu menu;
        boolean clicked;

        Job(String name) { this.name = name; }
    }

    private final PluginContext ctx;
    private final BooleanSupplier live;
    private final String command;
    private final Set<String> reported = new HashSet<>();   // lower case, this game
    private final Deque<Job> queue = new ArrayDeque<>();
    private Job current;
    private long sentAt;
    private volatile long movedAt;
    private boolean seen;
    private double x, y, z;
    private float yaw, pitch;

    Reporter(PluginContext ctx, BooleanSupplier live) {
        this.ctx = ctx;
        this.live = live;
        this.command = "/" + ctx.info().id() + ":check wdr ";
        ctx.events().on(TickEvent.class, e -> tick());
        ctx.events().on(PacketSendEvent.class, this::acted);
    }

    /** The [WDR] button for a flag line. */
    Button button(String name) {
        return Button.of("§c[WDR]", "§7Report §f" + name + " §7to Hypixel", command + name);
    }

    /** A new game: everyone can be reported again, and what was waiting is dropped. */
    void newGame() {
        dropAll();
        reported.clear();
        if (current != null && current.menu != null && !current.menu.closed()) current.menu.close();
        if (current != null && !current.clicked) gameEnded(current);
        current = null;
        dropTake();
    }

    /** Reports still waiting can't go any more: each says so. */
    private void dropAll() {
        for (Job job : queue) gameEnded(job);
        queue.clear();
    }

    private void gameEnded(Job job) {
        ctx.game().say("§cCouldn't report §f" + job.name + " §8(game ended)");
    }

    /** Hypixel's menu won't come for this report: the next menu (the shop) shows as usual. */
    private void dropTake() {
        if (ctx.game().controls() != null) ctx.game().controls().takeNextMenu(0, m -> { });
    }

    /** The button was clicked. */
    void request(String name) {
        if (!NAME.matcher(name).matches()) {
            ctx.game().say("§cNot a player name");
            return;
        }
        if (!live.getAsBoolean()) {
            ctx.game().say("§cReports only go from a game");
            return;
        }
        String key = name.toLowerCase(Locale.ROOT);
        if (!reported.add(key)) {
            ctx.game().say(ctx.game().name(name) + " §7was already reported this game");
            return;
        }
        long now = System.currentTimeMillis();
        // you're watched from now on: a full second of standing still before the /wdr
        if (current == null && queue.isEmpty()) movedAt = Math.max(movedAt, now);
        queue.add(new Job(name));
        ctx.game().say("Reporting " + ctx.game().name(name) + "§7…", "§7Sends once you stand still");
        pump();
    }

    /** Network thread. */
    private void acted(PacketSendEvent e) {
        if (ACTIONS.contains(e.name())) movedAt = System.currentTimeMillis();
    }

    private long stillFor(long now) { return now - movedAt; }

    private void tick() {
        // Only while a report is waiting or open: the player snapshot is shared for the whole tick, and
        // taking it at the start of every tick would hand other plugins a stale one (the nick book).
        if (current == null && queue.isEmpty()) {
            seen = false;
            return;
        }
        LocalPlayer me = ctx.game().player();
        if (me != null) {
            long now = System.currentTimeMillis();
            if (seen && (Math.abs(me.x() - x) + Math.abs(me.y() - y) + Math.abs(me.z() - z) > 0.003
                    || Math.abs(me.yaw() - yaw) + Math.abs(me.pitch() - pitch) > 0.3)) movedAt = now;
            x = me.x();
            y = me.y();
            z = me.z();
            yaw = me.yaw();
            pitch = me.pitch();
            seen = true;
        }
        pump();
    }

    private void pump() {
        long now = System.currentTimeMillis();
        if (current != null) {
            follow(current, now);
            if (current != null) return;
        }
        if (queue.isEmpty()) return;
        if (!live.getAsBoolean()) {
            dropAll();
            return;
        }
        if (now - sentAt < GAP_MS || stillFor(now) < STILL_MS) return;
        if (ctx.game().controls() == null) {
            failed(queue.poll(), "this client can't click menus");
            return;
        }
        Job job = queue.poll();
        job.tries++;
        job.sentAt = sentAt = now;
        job.menu = null;
        current = job;
        ctx.game().controls().takeNextMenu((int) MENU_WAIT_MS, menu -> opened(job, menu));
        ctx.game().sendChat("/wdr " + job.name + " cheating");
    }

    private void opened(Job job, ServerMenu menu) {
        if (current != job) {
            menu.close();
            return;
        }
        if (!TITLE.matcher(menu.title().replaceAll("§.", "")).find()) {
            menu.close();
            failed(job, "Hypixel didn't open its report menu");
            return;
        }
        job.menu = menu;
        job.openedAt = System.currentTimeMillis();
        job.clickAt = job.openedAt + ThreadLocalRandom.current().nextInt(CLICK_MIN_MS, CLICK_MAX_MS + 1);
    }

    /** Where the report being sent is at. */
    private void follow(Job job, long now) {
        ServerMenu menu = job.menu;
        if (menu == null) {
            if (now - job.sentAt > MENU_WAIT_MS) failed(job, "no report menu from Hypixel");
            return;
        }
        if (job.clicked) {
            if (menu.closed() || now - job.clickedAt > CLOSE_MS) {
                if (!menu.closed()) menu.close();   // Hypixel closes it after a submit; if it doesn't, we do
                current = null;
            }
            return;
        }
        if (menu.closed()) {
            failed(job, "Hypixel closed its menu");
            return;
        }
        // still since just before the /wdr went: else it's closed unclicked and tried again
        if (movedAt > job.sentAt - STILL_MS / 2) {
            menu.close();
            current = null;
            if (job.tries < TRIES) {
                queue.addFirst(job);
                ctx.game().say("Reporting " + ctx.game().name(job.name) + " §7when you stand still");
            } else {
                failed(job, "you didn't stand still");
            }
            return;
        }
        long changed = menu.changedAt();
        // Hypixel sends the menu twice (the player head fills in a moment later): wait for it to settle
        if (changed == 0 || now - changed < SETTLE_MS || now < job.clickAt) {
            if (now - job.openedAt > NO_SUBMIT_MS) {
                menu.close();
                failed(job, "no Submit Report in Hypixel's menu");
            }
            return;
        }
        for (int i = 0; i < menu.size(); i++) {
            Item it = menu.item(i);
            if (it == null || it.name() == null || !SUBMIT.matcher(it.name().replaceAll("§.", "")).find()) continue;
            if (!menu.click(i)) break;
            job.clicked = true;
            job.clickedAt = now;
            ctx.game().say("Reported " + ctx.game().name(job.name), "§7Sent §f/wdr " + job.name + " cheating");
            return;
        }
        if (now - job.openedAt > NO_SUBMIT_MS) {
            menu.close();
            failed(job, "no Submit Report in Hypixel's menu");
        }
    }

    private void failed(Job job, String why) {
        if (current == job) current = null;
        if (job.menu == null) dropTake();
        reported.remove(job.name.toLowerCase(Locale.ROOT));   // the button works again
        ctx.game().say("§cCouldn't report §f" + job.name + " §8(" + why + ")");
    }
}
