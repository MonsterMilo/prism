# Writing a Prism plugin

A plugin is a jar with a `plugin.properties` file and a class that implements `prism.api.Plugin`.
Prism loads it into the running game, reloads it whenever the jar changes, and gives it events,
commands, settings and the game's data. The same jar works on Lunar Client, Forge and vanilla 1.8.9.

## 1. Set up a project

Get `prism-api.jar` from the latest [release](https://github.com/MonsterMilo/prism/releases/latest).
Compile against it, but don't put it in your jar (Prism provides it). Target **Java 8**: vanilla
and Forge 1.8.9 run on Java 8, and a jar built for a newer Java won't load there.

With Gradle:

```groovy
plugins { id 'java' }
java { toolchain { languageVersion = JavaLanguageVersion.of(17) } }
tasks.withType(JavaCompile).configureEach { options.release = 8 }
dependencies { compileOnly files('libs/prism-api.jar') }
```

Or by hand: `javac --release 8 -cp prism-api.jar -d out src/**/*.java`, then `jar cf myplugin.jar -C out . plugin.properties`.

## 2. plugin.properties

At the root of the jar:

```properties
id=bed-timer
name=Bed Timer
version=1.0.0
main=bedtimer.BedTimerPlugin
description=Counts down to bed destruction
prism=0.16.0
icon=bed
```

| Key | Meaning |
|---|---|
| `id` | Lowercase letters, digits, `-` and `_`. Unique: it names your config and data folders. |
| `name` | Shown in the menu (60 characters at most). |
| `version` | Your version, like `1.2.0`. |
| `main` | Your class that implements `Plugin`, with a public no-argument constructor. |
| `description` | One line, shown in the menu (what it does, 300 characters at most). |
| `prism` | The oldest Prism version your plugin works with. Older Prism versions refuse to load it. |
| `icon` | Its icon in the menu and the app: a name from the icon set below, or your own PNG. Optional. |

### Icon

Pick the icon that says what your plugin does. Prism draws it in the in-game menu, the app's sidebar
and its plugin lists, in the theme's colours.

**From the icon set**: `icon=<name>`, one of these:

![Prism's icons](images/icons.png)

`block`, `gear`, `key`, `plus`, `bars`, `chart`, `person`, `people`, `tag`, `hourglass`, `clock`,
`shield`, `eye`, `map`, `compass`, `globe`, `home`, `dice`, `mask`, `hat`, `sparkle`, `star`, `heart`,
`speaker`, `headphones`, `mic`, `music`, `chat`, `bell`, `bolt`, `fire`, `flag`, `bed`, `sword`,
`pickaxe`, `crosshair`, `trophy`, `gem`, `cube`, `book`, `list`, `search`, `filter`, `bug`, `camera`,
`lock`, `ban`, `check`, `terminal`, `wand`, `wrench`.

The set lives in [`icons.txt`](../java/core/src/main/resources/prism/icons.txt) (a few lines of
shapes per icon). Missing one that fits? Open a pull request that adds it there.

**Your own**: put a PNG in your jar and name its path, like `icon=icon.png` (next to
`plugin.properties`). Prism uses only its alpha (how see-through each pixel is) and tints it like
the drawn icons, so draw it in one colour on a transparent background, as line art about 2 px thick
at 64x64 to match the others. Square, at most 512x512 and 256 KB.

With no `icon`, an unknown name or a PNG Prism can't read, the plugin gets the default icon (`block`).
Older Prism versions ignore the line.

## 3. The plugin class

```java
public class BedTimerPlugin implements Plugin {
    @Override
    public void onEnable(PluginContext ctx) {
        ctx.log().info("enabled");
        ctx.events().on(TickEvent.class, e -> { /* every game tick, on the client thread */ });
        ctx.commands().register("timer", "Shows the bed timer", call -> call.reply("§a42s"));
    }

    @Override
    public void onDisable() {
        // optional: event handlers, commands and scheduled tasks are removed for you
    }
}
```

`onEnable` runs once per load, and again after every hot reload. Register everything there.

## 4. Threads (read this one)

The game is single-threaded: its state may only be touched on the **client thread**.

- Runs on the client thread: ticks, rendering, key and mouse events, chat events, commands
  and everything you schedule with `ctx.scheduler()`.
- Doesn't: `onEnable`/`onDisable` (a Prism thread), packet events and connect/disconnect events
  (the network thread).
- Game data calls (`player()`, `world()`, `tabList()`, `sidebar()`) throw `IllegalStateException`
  off the client thread. From elsewhere, hop over with `ctx.scheduler().runOnClientThread(...)`.
- Never block the client thread (no network calls or sleeps in a handler). Do slow work on your own
  thread and come back with `runOnClientThread`.
- `ctx.game().say(...)`, `chat(...)` and `sendChat(...)` are safe from any thread. `say(line, hover)` and
  `chat(line, hover)` add text shown when the mouse is over the line.

### Chat style

Use `ctx.game().say(text)` for your lines: it starts them with Prism's `[Prism]` tag (drawn as a smooth
gradient) and makes the text grey, so plugins look like the rest of Prism. `prism.api.chat.Style` has the
rest: colour only names and values (`NUMBER` yellow, `PLACE` light purple, `GOOD` green, `BAD` red,
`VALUE` white), `source("Urchin")` last in dark grey, `SEP` (») between a title and its subject, `DASH`
between a name and its detail, and `RULE` plus `row(text, last)` for lists. Put player names through
`ctx.game().name(player)`: it gives the name in their team colour, which is how Prism always shows players.

```java
ctx.game().say(ctx.game().name("Kalamari_42") + " is a " + Style.BAD + "Sniper" + Style.source("Urchin"));
```

A line can end with buttons (`prism.api.chat.Button`) that run a command when clicked (yours or a server one), each with its own hover:

```java
ctx.game().say("Auto-blocked " + ctx.game().name(nick), "Why it was blocked",
        Button.of("§a[Unblock]", "Click to unblock", "/unblock " + nick));
```

## 5. Events

`ctx.events().on(Type.class, handler)` returns a `Subscription` you can `cancel()`.

| Event | When | Notes |
|---|---|---|
| `TickEvent` | every client tick (20 per second) | |
| `RenderOverlayEvent` | the HUD is drawn | draw with `ctx.game().draw()`, or better, add a HUD piece (8) |
| `RenderWorldEvent` | the world is drawn | |
| `KeyEvent`, `MouseButtonEvent` | key or button pressed/released | cancellable |
| `ChatReceiveEvent` | a chat line arrives | `message()` without colours, `formatted()`; cancel it, `replace(...)` the text, or `edit(...)` each part's text (keeps click and hover); `byPrism()` when it's the echo of what Prism or a plugin sent with `sendChat` |
| `ChatSendEvent` | the player sends chat | cancel it, or `setMessage(...)` |
| `PacketReceiveEvent`, `PacketSendEvent` | any packet | network thread; cancel or `replace(...)`; `name()` is the MCP name (`S02PacketChat`) |
| `ConnectEvent`, `DisconnectEvent` | joining or leaving a server | network thread |
| `TitleEvent` | a title or subtitle in the middle of the screen ("VICTORY!") | `kind()`, `text()` without colours, `formatted()` |
| `ContainerDrawEvent` | a chest-like menu (a server's shop) is drawn, its items on screen | `container()`, `tint(slot, color)` to mark a slot |
| `ContainerClickEvent` | you click a slot of a chest-like menu (cancellable) | `container()`, `slot()`, `button()`, `mode()`, `middleClick()` |
| `ChatScreenDrawEvent` | the chat screen is open, every frame | `mouseX()`, `mouseY()`, `width()`, `height()`; draw with `game().draw()` |
| `ChatScreenClickEvent` | a click on the open chat screen (cancellable) | `x()`, `y()`, `button()` |
| `ChatScreenKeyEvent` | a key typed on the open chat screen (cancellable) | `character()`, `key()` |
| `prism.api.nicks.NickNamedEvent` | the built-in Nicks plugin finds who a nick is | `nick()` (their tab UUID), `account()`, `nickName()`, `realName()` |
| `prism.api.tags.PlayerTaggedEvent` | the built-in Blacklist Tags plugin marks a player in your game (a tag, or a score of 50 or more) | `account()`, `name()`, `points()`, `statPoints()` (the part from Hypixel stats, not tags), `tags()`; once per player per game, again if their score rises |
| `prism.api.lobby.PregameEvent` | the built-in Pregame plugin handled your Bed Wars pregame join (`READY`: the lobby stays) or Auto Dodge leaves it (`DODGED`) | `kind()`, `reason()` |
| `PluginEnableEvent`, `PluginDisableEvent` | another plugin loads or unloads | |
| `ShutdownEvent` | Prism is stopping | |

A handler that throws is logged once and the other handlers still run.

## 6. Commands

```java
ctx.commands().register(Command.builder("timer")
        .alias("bt")
        .description("Shows the bed timer")
        .usage("[reset]")
        .completes(args -> Arrays.asList("reset"))   // Tab suggestions; without it, Prism guesses from usage
        .executes(call -> {
            if (!call.args().isEmpty() && call.arg(0).equals("reset")) reset();
            call.reply("§a" + seconds + "s");
        }).build());
```

`/timer` then runs your code instead of going to the server. Other `/` commands still reach the
server. If two plugins pick the same name, `/<pluginid>:timer` always reaches yours, and
`/prism help` lists everything. Throw `CommandException` to show the player an error.

Names Hypixel players type all the time (`p`, `party`, `pc`, `l`, `msg`, `r`, `g`, `nick`, `who`, `rq` and
the like) stay the server's: a plugin command or alias with one of those answers only as `/<pluginid>:name`,
and the log warns.

A button's command must start with `/` (`Button.of` refuses anything else).

## 7. Settings

Settings are saved per plugin, and the player changes them in the in-game menu or the app.

```java
Section hud = ctx.settings().section("hud", "HUD");
Setting<Boolean> show = hud.toggle("show", "Show timer", true).describe("Shows the timer on screen");
Setting<Integer> size = hud.slider("size", "Size", 2, 1, 4);
Setting<Corner> corner = hud.choice("corner", "Corner", Corner.TOP_LEFT);   // any enum
Setting<Integer> colour = hud.color("colour", "Colour", 0xFFFFFFFF);
Setting<Integer> key = hud.key("key", "Toggle key", 36);                     // LWJGL key code
hud.button("reset", "Reset", this::reset);
Setting<List<String>> cols = hud.picks("cols", "Columns", 4,              // up to 4, in the order picked
        Arrays.asList("Stars", "FKDR"), "Stars", "FKDR", "WLR", "Wins");

show.get();                                  // always the current value
show.onChange(v -> ctx.log().info("show = " + v));
```

Also `text(...)` and decimal sliders. A choice with more than a few options shows arrows and opens a
list; picks show as one row of chips, numbered in the order the player clicks them, so use them
instead of a choice per slot. Keep labels short and descriptions to what the setting does.

A setting that only matters while a switch is on can say so: it's greyed out (and can't be
clicked) while that toggle, or a source, is off. The value is kept; check `active()` where it matters.

```java
Setting<Boolean> dodge = d.toggle("on", "Auto dodge", false);
Setting<String> size = d.choice("size", "Party size", "3+", "2+", "3+", "4").needs(dodge);
Setting<Boolean> lookups = s.toggle("lookups", "Look nicks up", true).needs(urchin);   // a source
size.active();                               // false while Auto dodge is off
```

`section.source(urchin)` puts a source's key box among your settings (see 10), the same key as on
Sources and keys. The source's on switch stays on Sources and keys; your page shows a Turn on button
while it's off.

Tab list columns get an editor that looks like the tab list: `columns(...)` takes a `ColumnOption`
per column (name, heading, group, a sample cell for each of three example players). The player drags
columns into order, removes them, and adds more from a list grouped by `group`; `.warn("...")` asks
before one is added (say, it costs extra requests). `section.fold()` folds a section away behind a
Show button, for settings few players need.

A section can be laid out three ways; the values saved are the same, only the look changes:

- `Section.Layout.LIST` (the default): a row per setting, its description under the label.
- `Section.Layout.COMPACT`: one line per setting; the description shows when the mouse is over it.
  For long lists of short settings.
- `Section.Layout.TILES`: toggles as small tiles a few to a line, the description on hover. For many
  switches of the same kind (checks, alerts). Anything that isn't a toggle shows as a compact row under them.

```java
Section checks = ctx.settings().section("checks", "Checks").layout(Section.Layout.TILES);
```

```java
tab.columns("columns", "Columns", 6, Arrays.asList("Stars", "FKDR"), Arrays.asList(
        ColumnOption.of("Stars", "Lvl", "Bed Wars", "§6[1032✫]", "§a[438✫]", "§7[51✫]"),
        ColumnOption.of("FKDR", "FKDR", "Bed Wars", "§f2.73", "§a3.21", "§70.42"),
        ColumnOption.of("Guild", "Guild", "Guild", "§6[PRSM]", "§3[SKY]", "§8-").warn("Needs one more request per player.")));
```
Search in the menu and the app finds settings by label and description, so use the words players
would type.

Picks whose options change while the game runs (your party, say) use `livePicks(key, label, max)`;
set the options with `options(list)` from any thread. What's picked stays picked when it's no longer an option.

## 8. HUD pieces

Add something to the HUD and the player can move, resize and hide it in the HUD editor
(Prism page > Edit HUD, or `/prism hud`). Prism remembers where each piece goes and draws it after
the game's HUD, hidden while F1 or F3 is on.

```java
ctx.hud().add("timer", "Bed timer", Anchor.TOP_RIGHT, 4, 4, new HudPiece() {
    public float width(Canvas c, boolean example) {
        if (!running && !example) return 0;                   // 0 hides it this frame
        return c.textWidth(text(), 8, true) + 8;
    }
    public float height(Canvas c, boolean example) { return c.lineHeight(8) + 8; }
    public void draw(Canvas c, boolean example) {
        Palette p = c.palette();                              // the player's menu theme
        float w = width(c, true), h = height(c, true);
        c.shadow(0, 0, w, h, 5, 6, p.shadow());
        c.round(0, 0, w, h, 5, p.card());
        c.text(text(), 4, 4, 8, p.text(), true);
    }
});
```

- Draw from (0, 0), the piece's top left. Prism moves and scales it; text stays sharp at any scale.
- `example` is true in the editor: when there's nothing real to show, return a size and draw sample content.
- The anchor and distances are where it starts: `TOP_RIGHT, 4, 4` is 4 in from the top and right edges.
- `Canvas` has smooth text (`text`, `textWidth`, `lineHeight`, `fit`) and shapes (`rect`, `round`,
  `outline`, `shadow`, `gradient`) and graphs (`line` through points, `area` filled under it). `palette()` gives the theme's colours so your piece matches Prism.
- A piece that throws is logged and skipped for a few seconds. Pieces go away when the plugin is disabled.

## 9. Alerts

For things the player should notice (a nick in the lobby, a cheat flag). Declare each kind once; the
player picks where each kind goes (card, chat, sound, party chat) in an Alerts table on your page.

```java
AlertKind nick = ctx.alerts().kind("nick", "Nick", 0xFFFFAA00, Route.CARD, Route.SOUND);   // default routes
AlertKind cheat = ctx.alerts().kind("cheat", "Cheating", 0xFFFF5555, Route.CARD).priority(5);

nick.send("Kalamari_42", "is nicked");
cheat.alert().player("Kalamari_42").text("Scaffold (3 flags)")
        .party("Kalamari_42 is cheating (Scaffold)").send();
```

- Cards are one HUD piece ("Alert cards") for every plugin, in the player's theme. Alerts about the
  same player share a card. Only a few show at once (Prism page > Alert cards); the rest wait,
  highest `priority` first.
- Chat lines read `[Prism] Kalamari_42 is nicked`, the name in its team colour; `chat(...)` sets your own line, `hover(...)` the text shown when the mouse is over it.
- Sound plays `note.pling` unless you pick another with `sound(name, pitch)`. A burst plays once.
- A card reads the kind's label, then your text: "Nick is nicked". Write the text to follow the
  player's name. When the label is long for the table ("Teammate finals and beds"), give cards a
  shorter word with `tag("Teammate")`.
- `buttons(...)` puts buttons at the end of the chat line, like `Game.chat`.
- Party chat sends `/pc [Prism] Kalamari_42 is nicked`, a little apart, cut to 96 characters (the
  game cuts at 100); `party(...)` sets your own message, `party(null)` sends none. Leave it off by default.
- The table is your settings section `"alerts"`, so don't use that key yourself.

## 10. Web sources and keys

For web APIs that need the player's own key. The player pastes each key once on Prism's
Sources and keys page; Prism adds it to requests for the source's host and doesn't hand it to plugins.
This isn't a sandbox: a plugin runs with full access to the game and the player's files, so players
should only install plugins they trust.
Prism's own sources (Mojang, Urchin, Aurora, Tricklist, Xadia, Zumo, Aubrey, Winstreak, Caramel,
Denicker) can only be declared with
their real hosts, and another plugin's source with the same id must use the same host or a part of
the same site (`api.example.com` and `example.com`, never two names on a shared domain like
`duckdns.org`).

```java
Source urchin = ctx.sources().source("urchin", "Urchin", "Blacklist tags", "urchin.ws")
        .key("?key")                  // a query parameter; a header name like "API-Key"; or "{key}" for /api/{key}/... paths
        .test("/player/Technoblade"); // answers 200 when the key works (the page's Test button)
urchin.get("/player/" + name).thenAccept(r -> {
    if (r.ok()) parse(r.body());
    else ctx.log().info("urchin: " + (r.status() == 0 ? r.error() : "answered " + r.status()));
});

ctx.sources().hypixel().get("/v2/player?uuid=" + uuid);   // Prism's Hypixel source
```

- Callbacks run on a Prism web thread (or yours): hop to the client thread (`scheduler().runOnClientThread`) before touching the game.
- A source that's off, has no key, or is rate limited answers at once with status 0 and `error()`.
- `keyRefused()` is true once the source turned the pasted key down (401 or 403), until the player pastes another.
- Every plugin naming the same id shares one source and one key; the host can't change, except to
  another host of the same site (`bordic.xyz` and `api.bordic.xyz`). The key stays when a plugin goes.
- `.optionalKey()`: the API also answers without a key; requests go out either way.
- `.spacing(ms)`: at least `ms` between this source's requests, from every plugin that uses it together; a request that comes sooner waits for its turn. `turnIn()` says how long until the next free turn.
- The host can carry a port (`"api.example.com:8080"`). An API without https takes `"http://"` in front;
  its key then travels unencrypted, so use it only when the API offers nothing else.
- Hypixel: Prism tracks its rate limit for all plugins together, and `/v2/player?uuid=` answers are
  shared by every plugin for a minute, so asking again costs nothing. Cache answers, ask only about players in
  your game, and never ship a key in your plugin (Hypixel's rules).

## 11. Game data

On the client thread, each call returns a snapshot:

- `ctx.game().player()`: you (position, health, food, inventory, armour, held item, team, game mode), or null outside a world.
- `ctx.game().world()`: players and other entities nearby, and `blockAt(x, y, z)`.
- `ctx.game().tabList()`: in the order it's shown, with teams, ping and skin (`textures()`, the base64 skin data).
- `ctx.game().tabEntry(name)`: one player's tab entry, also past the 80 `tabList()` gives (some servers list everyone online).
- `ctx.game().sidebar()`: the scoreboard's title and lines.
- `ctx.game().belowNames()`: the numbers under players' names (often their health), by name.
- `ctx.game().player().effects()`: your potion effects (`id()` like `"speed"`, `amplifier()`, `seconds()` left).
- `ctx.game().container()`: the chest-like menu that's open (`title()`, `size()`, `item(slot)` with name and lore), or null.
- `ctx.game().chatBox()`: the chat box. `filter(text -> ...)` hides messages (they come back when you cancel it or call `refresh()`), `heads(text -> name)` draws a player's face before their messages (`headsAvailable()` is false on clients that draw the chat their own way, like Lunar), `open()` and `input()` tell what's typed.
- `ctx.game().visuals()`: `hotbarSlide()` makes the hotbar's selection slide; `hitboxColors(uuid -> 0xRRGGBB)` colours players' hitboxes (F3+B); `actionBar(() -> text)` keeps a line in the action bar above the hotbar (over the server's own action bar text, which shows only while no plugin has a line). Cancel the subscription to undo.
- `player.npc()` tells real players from a server's NPCs and bots.
- `Text.plain(s)` removes `§` colour codes.

### Hypixel

From Hypixel's Mod API (no key needed), on hypixel.net only:

```java
Location loc = ctx.hypixel().location();   // null until Hypixel says where you are
if (loc != null && loc.is("BEDWARS") && loc.inGame()) { ... }   // loc.mode() is "BEDWARS_EIGHT_TWO" etc.
ctx.events().on(LocationEvent.class, e -> ...);   // each time you change server
ctx.hypixel().party().thenAccept(p -> ...);       // your party's members and roles
```

`party()` can complete on any thread, even right away: hop to the client thread before touching the game.

### Acting as the player

`ctx.game().controls()` (null where Prism can't) turns the camera (`turn(yaw, pitch, ms)`), picks a hotbar
slot, uses the held item and clicks entities. `takeNextMenu(ms, menu -> ...)` keeps the next menu the
server opens off the screen and hands it over as a `ServerMenu` to read and click. Call it on the client
thread. Only for helpers the player starts (a command, a key), never for playing in their place.

### Blacklist Tags lookups

Post a `prism.api.tags.TagsRequest` on the client thread to have the built-in Blacklist Tags look up a
player who isn't in tab. If `taken()` is false afterwards, Blacklist Tags is off; otherwise `answer()`
completes on the client thread. It may change in a minor version, like `PlayerTaggedEvent` and `PregameEvent`.

Post a `prism.api.tags.TagsScan` with up to 100 accounts to ask which of them Aurora tags, without
showing anything (players seen in a lobby). Only Aurora is asked. `answer()` maps each tagged player to
their tag types, or is null when the lookup failed; it may change in a minor version too.

### Tab list columns

Add columns to the tab list, between the names and the ping. Prism draws the tab list like the
game does, and only while a column has something in it.

```java
TabColumn fkdr = ctx.tab().column("fkdr", "FKDR");
fkdr.set(uuid, "§a3.21");                        // one cell; null or "" empties it
ctx.tab().sortBy(id -> score(id));                // higher first within each team; NaN keeps the game's order
ctx.tab().label(uuid, " §c[NICK]");               // text right after their name; null takes it away
ctx.tab().icons(uuid, TabIcon.of("mdi-alert-decagram", 0xFF0000));   // small icons after the name and labels; none takes them away
ctx.tab().rowColor(uuid, 0x70FF5555);             // shades their row (ARGB, see-through); 0 takes it away
ctx.tab().footer("§7Next diamond §f0:14");       // lines under the server's footer (\n between lines); null takes them away
ctx.tab().hideFooterLines(line -> line.contains("STORE.HYPIXEL.NET"));   // hides server footer lines (plain text); null shows them
ctx.tab().heads(false);                             // hides players' heads (ping(false) hides ping bars)
ctx.tab().opacity(40);                              // background opacity in percent; 100 is the game's
```

- Cells and headings take `§` colours. Clear a column with `clear()` when the game changes.
- Icons are [Material Design Icons](https://pictogrammers.com/library/mdi/) by name; Prism has the ones in
  `java/core/src/main/resources/prism/tab-icons.txt`, and `hasIcon(name)` says whether a name is one of them.
- One plugin sorts the tab list at a time (the last to call `sortBy`).
- `rows(...)` shows only the rows you give, in your order, instead of everyone; null shows everyone again:

```java
ctx.tab().rows(Arrays.asList(
        TabRow.player(me),                        // the way the game shows them; left out while they're not listed
        TabRow.line("§7Opponents"),                // a line of text
        TabRow.player(them, "§cSteve")));         // your own text; stays when the server stops listing them
```
- `prism.api.json.Json` reads web answers: `Json.parse(body)`, then `Json.at(root, "player.stats.Bedwars")`.

### Name tags

Lines above players' names, drawn by the game the way it draws the name (same distance and walls):

```java
NametagLine line = ctx.nametags().line("stats");
line.set(uuid, "§6[1234✫] §7FKDR §a3.21");   // null or "" removes it
```

### Windows

A window in the middle of the screen, in the menu's theme, for lookups and other things to read.
Prism draws the frame, title and close button and scrolls your content; Esc closes it.

```java
ctx.screens().open(new Panel() {
    public String title() { return "Technoblade"; }
    public float draw(Canvas c, float width, float mouseX, float mouseY) {
        c.text("§6[3020✪] §fTechnoblade", 0, 0, 10, c.palette().text(), true);
        return 14;   // the content's height
    }
});
```

## 12. The game's own classes

When the API doesn't cover something, use the game directly. Its names differ per client: MCP
names on Lunar, MCP class names with SRG member names on Forge, and obfuscated names on vanilla.
Give all of them and Prism picks the right one:

```java
Game g = ctx.game();
Class<?> mc = g.gameClass("net.minecraft.client.Minecraft", "ave");
Object minecraft = g.method(mc, "getMinecraft", "func_71410_x", "A").invoke(null);
Object player = g.field(mc, "thePlayer", "field_71439_g", "h").get(minecraft);
```

Look the names up in the 1.8.9 mappings (MCP `stable_22`, and the SRG/notch names in
`joined.srg`). Packets work the same way: build them with `gameClass(...)` and send them with
`ctx.network().send(packet)`, or hand one to the game with `receive(packet)`.

## 13. Files and logging

- `ctx.dataFolder()`: your own folder (`data/<id>/`) for anything you want to keep.
- `ctx.log()`: writes to `logs/prism.log` with your plugin's name.

## 14. Testing

Drop the jar into the plugins folder (**Open folder** in the app). A jar that didn't come from the
catalog starts off: turn it on once (in the app or the menu) and Prism remembers its id. After that it
loads within a second and reloads every time you rebuild. If it fails to load, chat says so and `logs/prism.log` has
the reason. [`java/example-plugin`](../java/example-plugin) shows most of the above in one file.

## 15. Publishing

1. Put the source on GitHub (public) and make a release with **exactly one** `.jar` attached (the
   plugin, with its `plugin.properties`).
2. Submit the release on the [plugins page](https://monstermilo.github.io/bedwars-frontend/plugins.html).
3. Once approved, players can install it from **Get plugins** in the app or in game
   (or `/prism install <id>`).

Approval pins the jar's download link, size and SHA-256, so what players get is exactly what was
reviewed. Your plugin id stays with your repository: updates must come from the same repo. For a new
version, make a new release and submit it the same way.
