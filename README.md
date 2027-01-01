# Prism

An open-source plugin platform for Minecraft 1.8.9. Prism loads into a running game
(Lunar Client, Forge or vanilla) and runs Java plugins inside it, with an in-game menu,
one-click plugin installs and updates that install themselves.

<p>
  <img src="docs/images/menu.png" width="49%" alt="The Prism menu in game">
  <img src="docs/images/drawer.png" width="49%" alt="The drawer layout, with a plugin's settings open">
</p>

Built-in features:
- **Stats**: Bed Wars, Duels, SkyWars and other games' stats in tab, above names and in /player; /session
- **Nicks**: spots nicked players and finds who they are
- **Blacklist Tags**: who in your game is on a blacklist
- **Pregame**: parties and snipers in your lobby, Auto Dodge
- **Anticheat**: cheat checks on the players in your Bed Wars games
- **Helpers**: generator and event timers, team status
- **Visuals**: chat tabs, search, chat heads, team hitboxes

## Using it

1. Download `Prism.exe` from the latest [release](https://github.com/MonsterMilo/prism/releases/latest).
   Keep it in its own folder, like `Prism` in your user folder: the app updates itself there.
2. Start Minecraft 1.8.9 (Lunar Client, Forge or vanilla) and run `Prism.exe`.
3. Prism injects on its own (or press **Inject**). You'll see `[Prism] Loaded` in chat.
   If injecting doesn't work (Badlion, or Windows blocks it), close the launcher and press **Start** under
   **Start with Prism** instead: it opens Lunar Client or Badlion Client with Prism loaded from the game's start.
4. Get plugins from **Get plugins** in the app, or drop plugin `.jar` files into the plugins folder (**Open folder** in the app).
   A jar that isn't from **Get plugins** starts off: turn it on once if you trust where it came from (plugins can do
   anything a program on your PC can). Plugins reload by themselves when a jar changes.
5. Press **Right Ctrl** in game (or type `/prism`) to open the menu (a window, or a drawer on the right: Prism → Layout): switch plugins on or off and
   change their settings. Pick the menu's colours under **Prism → Theme** (Classic by default, or Frost, Neon,
   Midnight, Cozy or Mono). The app can do the same, even while the game is closed (once Prism has run in a game), and uses the same theme. Commands work too:
   `/prism plugins`, `/prism off <plugin>`, `/prism settings <plugin>`, `/prism set <plugin> <setting> <value>`.

The app checks for new versions every hour (click the version to check now) and shows **Update** when one is out; one click installs it and
restarts the app. A game still running the older Prism shows **Reload**.

**Get plugins** in the app lists the plugins approved on the [website](https://monstermilo.github.io/bedwars-frontend/plugins.html):
install, update or remove them in one click. Each download must match the jar approved there. In game,
**Get plugins** in the menu (or `/prism browse`, `/prism install <plugin>`) does the same.

<p>
  <img src="docs/images/app.png" width="49%" alt="The Prism app: games and app settings">
  <img src="docs/images/app-plugin.png" width="49%" alt="A plugin's page in the app">
</p>

Everything lives in `%APPDATA%\Prism`: `plugins\`, `config\` (settings), `data\`, `logs\prism.log`.

## Writing a plugin

A plugin is a Java 8 jar with a `plugin.properties` and a class that implements `Plugin`:

```java
public class HelloPlugin implements Plugin {
    @Override
    public void onEnable(PluginContext ctx) {
        Setting<Boolean> show = ctx.settings().section("hud", "HUD").toggle("show", "Show label", true);
        ctx.events().on(RenderOverlayEvent.class, e -> { if (show.get()) ctx.game().draw().text("§dHello", 4, 4, -1); });
        ctx.commands().register("hi", "Says hi", call -> call.reply("Hi!"));   // /hi
    }
}
```

Events (ticks, rendering, keys, mouse, chat, packets, connecting), commands, settings that show up
in the menu, game data (you, players, entities, blocks, tab list, sidebar), the game's own classes
on every client, and publishing to the catalog: see the **[plugin guide](docs/PLUGINS.md)** and
[`java/example-plugin`](java/example-plugin). How Prism works inside: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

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

Prism doesn't collect any data about you. It only connects to:
- GitHub (`api.github.com`, `github.com`), to check for and download Prism updates and plugins;
- the Prism website's plugin list (`bedwars-backend.onrender.com`), to show the approved plugins and, with the
  Sniper finder on, get the shared sniper list and which of them just joined or left a Bed Wars lobby, and with the
  Ping column on, get the pings of the players in your tab list;
- the sources on **Sources and keys** (Mojang, Aurora, and any you add a key for), to look up players
  you meet. Turn any source off there.

Plugins you add yourself can connect to other sites.

Prism only changes files in its own folder (`%APPDATA%\Prism`) and the folder `Prism.exe` is in
(for updates). To uninstall, delete both.

## Good to know

- Prism only runs inside your own game. It does not touch the client's files.
- Injecting into a client may be against that client's terms. Use it at your own risk.
- Some antivirus tools flag injectors. The full source is here so you can build it yourself.
- The menu uses the [Inter](https://github.com/rsms/inter) font (SIL Open Font License, see
  `java/core/src/main/resources/prism/fonts/Inter-LICENSE.txt`).
- The icons in the tab list are [Material Design Icons](https://pictogrammers.com) (Apache License 2.0).
- The client logos in the app belong to their owners (Lunar Client, Badlion, Mojang) and only
  show which game is which.

MIT licensed.
