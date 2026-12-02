# Prism

An open-source plugin platform for Minecraft 1.8.9. Prism loads into a running game
(Lunar Client, Forge or vanilla) and runs Java plugins inside it.

> Status: early. Injection, the Java core, plugin loading with hot reload, the desktop app,
> game events (ticks, HUD/world rendering, keys and mouse), packets, chat, commands, plugin
> settings and the in-game menu work.
> Features come next.

## Using it

1. Download `Prism.exe` from the latest [release](https://github.com/MonsterMilo/prism/releases/latest).
   Keep it in its own folder, like `Prism` in your user folder: the app updates itself there.
2. Start Minecraft 1.8.9 (Lunar Client, Forge or vanilla) and run `Prism.exe`.
3. Prism injects on its own (or press **Inject**). You'll see `[Prism] Loaded` in chat.
4. Drop plugin `.jar` files into the plugins folder (**Open folder** in the app).
   Plugins reload by themselves when a jar changes.
5. Press **Right Ctrl** in game (or type `/prism`) to open the menu (a window, or a drawer on the right: Prism → Layout): switch plugins on or off and
   change their settings. Pick the menu's colours under **Prism → Theme** (Frost, Classic, Neon,
   Midnight, Cozy or Mono). The app can do the same, even while the game is closed. Commands work too:
   `/prism plugins`, `/prism off <plugin>`, `/prism settings <plugin>`, `/prism set <plugin> <setting> <value>`.

The app checks for new versions every hour (click the version to check now) and shows **Update** when one is out; one click installs it and
restarts the app. A game still running the older Prism shows **Reload**.

Plugins → **Browse** lists the plugins approved on the [website](https://monstermilo.github.io/bedwars-frontend/plugins.html):
install, update or remove them in one click. Each download must match the jar approved there. In game,
**Get plugins** in the menu (or `/prism browse`, `/prism install <plugin>`) does the same.

Everything lives in `%APPDATA%\Prism`: `plugins\`, `config\` (settings), `data\`, `logs\prism.log`.

## Writing a plugin

Compile against `prism-api.jar` for Java 8 (`--release 8`): vanilla and Forge 1.8.9 run on Java 8. Add a `plugin.properties` to the jar:

```properties
id=example
name=Example
version=1.0.0
main=example.ExamplePlugin
description=Shows what a plugin can do
prism=0.11.0
```

`description` is shown in the menu; `prism` is the oldest Prism version the plugin works with.

```java
public class ExamplePlugin implements Plugin {
    @Override
    public void onEnable(PluginContext ctx) {
        ctx.game().chat("§dHello!");
        ctx.events().on(RenderOverlayEvent.class, e -> ctx.game().draw().text("§dHi", 4, 4, -1));
        ctx.events().on(KeyEvent.class, e -> { if (e.key() == 30) e.cancel(); });   // block A
        ctx.events().on(ChatReceiveEvent.class, e -> { if (e.message().contains("spam")) e.cancel(); });
        ctx.commands().register("hi", "Says hi", call -> call.reply("Hi!"));          // /hi

        Section hud = ctx.settings().section("hud", "HUD");
        Setting<Boolean> show = hud.toggle("show", "Show label", true);
        Setting<Integer> color = hud.color("color", "Colour", 0xFFB37DFF);
        ctx.events().on(RenderOverlayEvent.class, e -> { if (show.get()) ctx.game().draw().text("Hi", 4, 14, color.get()); });
    }
}
```

Events: `TickEvent`, `RenderOverlayEvent`, `RenderWorldEvent`, `KeyEvent`, `MouseButtonEvent`,
`ChatReceiveEvent`, `ChatSendEvent`, `PacketReceiveEvent`, `PacketSendEvent`, `ConnectEvent`, `DisconnectEvent`,
`PluginEnableEvent`, `PluginDisableEvent`, `ShutdownEvent`.

Commands: `/name args` runs a registered command instead of going to the server (other `/`
commands still reach the server). Use `Command.builder(...)` for aliases and usage text;
`/prism help` lists everything, and `/pluginid:name` always works if two plugins pick the same name.
`ctx.game().sendChat("/play bedwars_eight_one")` sends chat or commands as the player.

Settings: toggles, sliders, choices (strings or enums), text, key bindings, colours and buttons,
grouped in sections. Values are saved per plugin and the player edits them in the in-game menu or the app;
`setting.get()` always has the current value and `onChange` tells you when it changes.

Game data: `ctx.game().player()` (you: position, health, food, inventory, armour, team, game mode),
`world()` (players and all other entities nearby, `blockAt(x, y, z)`), `tabList()` (in the order it's
shown, with teams and ping) and `sidebar()` (title and lines). `player.npc()` tells real players
from a server's NPCs. Each call returns a snapshot; read them on the client thread (commands, scheduler
tasks and game events like ticks, keys and chat run there; `onEnable`, packet and connect events don't). `Text.plain(s)` removes `§` colour codes.

Packets: cancel or `replace()` them in the packet events, or use `ctx.network().send(packet)` /
`receive(packet)` with the game's own packet classes.

The game's own classes have different names on each client (MCP on Lunar, SRG members on Forge,
obfuscated on vanilla). Give all of them and Prism picks the right one:
`game.gameClass("net.minecraft.client.Minecraft", "ave")`,
`game.field(owner, "thePlayer", "field_71439_g", "h")`, `game.method(owner, "getMinecraft", "func_71410_x", "A")`.

See [`java/example-plugin`](java/example-plugin) and [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Building

Needs Rust, a JDK 17+ and Gradle. On Linux, also `mingw-w64` and
`rustup target add x86_64-pc-windows-gnu` (it cross-compiles for Windows).

```sh
./build.sh        # dist/Prism.exe, dist/prism-api.jar, dist/example-plugin.jar
tests/run.sh      # end-to-end test against a stand-in game (Linux)
```

To release: bump the version (`Cargo.toml`, `java/build.gradle`, `Prism.VERSION`) and add its notes to
`CHANGELOG.md` (`tools/version.sh` checks both). Merging to `main` publishes the GitHub Release
the app updates from.

## Code signing policy

Free code signing provided by [SignPath.io](https://about.signpath.io), certificate by
[SignPath Foundation](https://signpath.org) (being set up; releases are unsigned until then).

- Only `Prism.exe` built by this repository's GitHub Actions from `main` is signed.
- Committers and reviewers: [MonsterMilo](https://github.com/MonsterMilo)
- Approvers (approve each signing request): [MonsterMilo](https://github.com/MonsterMilo)

### Privacy

Prism doesn't collect or send any data about you. It only connects to:
- GitHub (`api.github.com`, `github.com`), to check for and download Prism updates and plugins;
- the Prism website's plugin list (`bedwars-backend.onrender.com`), to show the approved plugins.

Prism only changes files in its own folder (`%APPDATA%\Prism`) and the folder `Prism.exe` is in
(for updates). To uninstall, delete both.

## Good to know

- Prism only runs inside your own game. It does not touch the client's files.
- Injecting into a client may be against that client's terms. Use it at your own risk.
- Some antivirus tools flag injectors. The full source is here so you can build it yourself.
- The menu uses the [Inter](https://github.com/rsms/inter) font (SIL Open Font License, see
  `java/core/src/main/resources/prism/fonts/Inter-LICENSE.txt`).

MIT licensed.
