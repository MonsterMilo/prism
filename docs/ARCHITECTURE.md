# How Prism works

```
Prism.exe (Rust)                     the game (javaw.exe)
 ├─ finds games (window + jvm.dll)    ┌───────────────────────────────────────┐
 ├─ writes bin\prism_agent-<b>.dll ──▶│ prism_agent.dll (Rust)                 │
 │   and bin\prism-core-<b>.jar       │  ├─ JNI_GetCreatedJavaVMs → attach     │
 └─ LoadLibraryW via remote thread    │  ├─ finds Minecraft's class loader     │
                                      │  ├─ URLClassLoader(core jar, game CL)  │
                                      │  └─ prism.core.Prism.start(...)        │
                                      │ prism-core.jar (Java 8 bytecode)       │
                                      │  ├─ plugin manager (hot reload)        │
                                      │  ├─ event bus, scheduler, logging      │
                                      │  └─ plugins (each its own class loader)│
                                      └───────────────────────────────────────┘
```

## Native side (`native/`)

- **inject**: lists visible windows whose process has `jvm.dll` loaded, and loads the agent with
  `VirtualAllocEx` + `WriteProcessMemory` + `CreateRemoteThread(LoadLibraryW)`.
- **agent**: `DllMain` starts a thread that attaches to the JVM as a daemon thread, gets JVMTI
  (with `can_retransform_classes` for the hook system) and waits until Minecraft is loaded.
  It finds the game's class loader with JVMTI (the loader that defined the loaded `Minecraft`
  class), falling back to the threads' context class loaders, and detects the names the client uses:

  | names | detected by | clients |
  |---|---|---|
  | `mcp` | `Minecraft.getMinecraft()` | Lunar |
  | `srg` | `Minecraft.func_71410_x()` | Forge |
  | `notch` | `ave.A()` | vanilla, OptiFine, Badlion |

  The core jar is loaded by a `URLClassLoader` whose parent is the game's loader, so core and
  plugins can use Minecraft classes. The agent registers the natives of `prism.core.Native`
  (log, unload, retransform class).
- **Unload**: the app creates `bin\unload-<pid>`. The agent calls `Prism.stop()`, unregisters its
  natives, closes the core's class loader, detaches and frees the DLL. The game keeps running.
- Files are named per build (`-<build>`), so a new version never needs to overwrite a DLL or jar
  a running game still holds.
- **Updates** (`app/src/update.rs`): the app reads GitHub's latest release every hour (and when its window gets focus), takes
  `Prism.exe` only from this project's release downloads and checks it against `Prism.exe.sha256`.
  Once releases are code signed, the new exe must have the same signer as the running one. The
  running exe is renamed to `Prism.exe.old` (Windows allows that, not overwriting), the new one
  takes its place and is started with `--updated`; the old one exits only after the new one has
  shown its window (within 30 s), otherwise it stops it and puts itself back. The new one then
  deletes the `.old`. The agent and core are
  inside the exe, so this updates everything. A game keeps the build it loaded (its DLL name says
  which); the app offers **Reload** (unload, then inject the new build).
- **Plugin catalog** (`app/src/catalog.rs`): the website's plugins page is the catalog. Submitting
  a release there checks it holds one plugin jar; approving it pins that jar's URL, size and SHA-256,
  and a plugin id stays with the repo it was first approved from. The app reads
  `/site/plugins/catalog` (newest approved version of each plugin), downloads only from that
  plugin's GitHub releases, checks size, hash and the jar's own id, then writes it atomically into
  `plugins\` (over the file that held the plugin, when updating). The core's hot reload does the rest.
  In game, `prism.core.Catalog` does the same checks for the menu's **Get plugins** page and
  `/prism install` (on a Prism thread; `-Dprism.catalog.url`/`.downloads` point tests elsewhere).
- **Releases**: CI publishes `v<version>` from `main` when that release doesn't exist yet, with
  the version's `CHANGELOG.md` section as notes (shown in the app as "What's new").

## Java side (`java/`)

- **api**: what plugins compile against (`Plugin`, `PluginContext`, `EventBus`, `Scheduler`,
  `Game`, `Logger`).
- **core**: `Prism` (start/stop), `PluginManager`, `Bus`, `Tasks`, `ClientThread`.
  - Plugins are copied to `cache\plugins\` before loading, so the original jar is never locked.
    The folder is scanned every second; a changed jar is reloaded once it stops changing.
  - Each plugin gets its own class loader and context. Its event handlers and tasks are removed
    when it is disabled, and one failing plugin never affects another.
  - Game state is only touched on the client thread. `Scheduler` runs work there through
    `Minecraft#addScheduledTask`, found by its shape, so it works with every naming scheme.

## Hooks (`prism.core.hook`)

Prism patches a few game methods to raise its events:

| event | method (MCP / SRG) | where |
|---|---|---|
| `TickEvent` | `Minecraft.runTick` / `func_71407_l` | start |
| `RenderOverlayEvent` | `GuiIngame.renderGameOverlay` / `func_175180_a` | every return |
| `RenderWorldEvent` | `EntityRenderer.renderWorldPass` / `func_175068_a` | before `renderHand` |
| (packets) | `NetworkManager.channelActive` | start: adds the packet handler |
| `KeyEvent`, `MouseButtonEvent` | `KeyBinding.setKeyBindState` / `func_74510_a`, then `KeyBinding.onTick` / `func_74507_a` | start, cancelable (a cancelled press doesn't count for `isPressed()` either) |
| `ChatReceiveEvent` | `NetHandlerPlayClient.handleChat` / `func_147251_a` | start, cancelable |
| commands, `ChatSendEvent` | `EntityPlayerSP.sendChatMessage` / `func_71165_d` | start, cancelable, message write-back |

- The agent retransforms a class (JVMTI `RetransformClasses`) with its ClassFileLoadHook switched on
  only for that call. The hook passes the class's current bytes to a Java transformer, so Prism
  patches what the game is really running (a client's own patches stay).
- The patch is ASM (bundled, moved to `prism.shadow.asm`). The added code is
  `((Predicate) prism.boot.HookTable.HOOKS.get("prism.hook.<id>")).test(args)`: `HookTable` is a
  one-field class the core writes to `cache/boot/` and the agent adds to the bootstrap class path
  (JVMTI `AddToBootstrapClassLoaderSearch`), so every class loader sees it and the game's never
  needs to see Prism. Where a class's loader can't see it (or the path isn't plain ASCII), that
  class's hooks use `System.getProperties()` instead. A cancelable hook returns early when the
  handler says so.
- A hook can write values back: the handler changes its args array and the method continues with
  the new values (used to edit outgoing chat).
- On unload every patched class is retransformed without the hook, which puts back the original.
  The handler is set before patching and never removed: on unload it becomes a no-op made by a
  JDK class, because a thread can still be inside the old patched code (JVMTI only swaps code for
  new calls). Every handler is wrapped so nothing it throws reaches the game.

## Packets (`prism.core.net`)

- A Netty handler named `prism_packets` goes into each client connection's pipeline, right before
  Minecraft's `packet_handler`, where packets are decoded objects both ways.
- New connections are caught by the `NetworkManager.channelActive` hook; the connection already
  open when Prism starts is found through `Minecraft → NetHandlerPlayClient → NetworkManager`.
  Singleplayer's server-side NetworkManager (direction SERVERBOUND) is skipped.
- A connection only counts once Minecraft's connection state (the channel's `protocol` attribute)
  is PLAY. Server list pings (STATUS) and the login phase pass through with no events, so
  `ConnectEvent` means a real join and `Network` always points at the game's connection.
- `PacketReceiveEvent` / `PacketSendEvent` can be cancelled or replaced. `Network.send()` writes from
  the handler's own context (straight to the encoder) and `receive()` fires from it (straight to the
  game), so neither raises an event. Events run on the Netty thread.
- Titles: `S45PacketTitle` is read on the Netty thread (`game.Titles`, through the names table) and
  posted as `TitleEvent` on the client thread; only TITLE and SUBTITLE, not times or clear.
- On unload the handler is removed from every pipeline before the core's class loader closes.

## Chat and commands (`ChatService`, `CommandRegistry`)

- The game calls `handleChat` on the network thread first, only to re-queue it on the client thread.
  Prism skips that first call, so `ChatReceiveEvent` fires once, on the client thread (the thread
  is learned from the tick hook). Replacing a message swaps the packet's chat component.
- Outgoing chat: a message whose first word is a registered command runs it and never reaches
  the server; anything else raises `ChatSendEvent`. Commands typed in the chat box are caught in
  `GuiScreen.sendChatMessage(String, boolean)` (hook `chat-command`), before Forge's client commands,
  so a Forge mod that registers the same word (e.g. an older Prism mod's `/prism`) can't take it.
  `EntityPlayerSP.sendChatMessage` (hook `chat-send`) catches everything else.
- Name clashes: the first registration owns the name; `/ownerid:name` always works. `/prism`
  (menu, help, plugins, on/off, settings, set, version) is Prism's own and the plugin id `prism` is reserved.
- `Game.sendChat` calls `sendChatMessage` with a thread-local flag set, so it skips commands and events.

## Settings and plugins on/off (`PluginSettings`, `config\`)

| file | written by | what |
|---|---|---|
| `config\prism.json` | app, `/prism on/off` | `{"disabled": [plugin ids]}` |
| `config\<id>.json` | core, app | setting values, `{"section.key": value}` (colours `"#AARRGGBB"`, choices by name) |
| `config\<id>.schema.json` | core | sections and settings (type, label, default, range, options) so the app can show them while the game is closed |
| `config\actions\<id>@<key>` | app | a button press; the core runs it and deletes the file |
| `config\prism.settings.json` (+ `.schema.json`) | core, app | Prism's own settings (menu key, theme, menu opacity, plugin messages); buttons as `prism.settings@<key>` |

- Every write is atomic (temp file, then rename), by both sides. The core polls once a second: values
  the app changed are loaded (listeners fire on the client thread), dirty values are saved, the
  disabled list is applied (plugins start or stop) and button presses run.
- Neither side drops the other's edits: the core only writes a file it has seen in its current state
  (otherwise it reads it first and keeps its own unsaved keys), and the app re-reads before each change.
- Saved values that don't fit the setting (wrong type, unknown choice) fall back to the default with
  a warning; unknown keys are kept, so an older plugin version never wipes newer settings.
- JSON is Prism's own small parser (`prism.core.config.Json`), so nothing clashes with the game's libraries.

## In-game menu (`MenuService`, `prism.core.menu`)

- `ScreenFactory` generates `PrismScreen extends GuiScreen` with ASM at runtime (Prism isn't built
  against Minecraft) in a child of the core's loader; its methods call the static `MenuBridge`,
  which forwards to `Menu`. Opened with `displayGuiScreen` on the next tick (so a `/prism` typed in
  chat opens it after the chat has closed); the menu key (default Right Ctrl, a Prism setting) is
  read from the keyboard every tick, since clients may keep keys from the game (Lunar opens its own
  menu on Right Shift and never passes it on), and cancelled as a `KeyEvent` when it does arrive. Unloading Prism closes it and frees its textures.
- Drawing is plain GL11 inside `glPushAttrib(GL_ALL_ATTRIB_BITS)`/`glPopAttrib`, so the game's
  GlStateManager cache stays right. `Paint` draws anti-aliased (feathered) rounded shapes at the real
  pixel scale; `Text` rasterises Inter with Java2D into a texture per pixel size, so text stays sharp
  at every GUI scale.
- Themes (`Theme`): six colour palettes (Classic is the default), picked by the core
  setting `menu.theme`. The window is frosted glass: `Paint.blurBehind` copies the screen into a
  mipmapped texture and draws it from a smaller mip level at nine offsets (GL 1.4, no shaders), then
  the theme's see-through colours go on top. If the driver can't, the menu just skips the blur.
- Pages: Prism's own settings, then one per plugin (switch in the header, settings in cards), then
  Get plugins (cards from `Catalog`). Rows are built from the same `Settings` objects the app reads
  from the schema files.
- Layouts (core setting `menu.layout`): **Sidebar** (page list on the left of a centred window) or
  **Drawer** (a full-height panel on the right; every page is a row, its settings open under it, Get
  plugins from the footer). Both draw rows with the same `Menu.drawRow`.
- Search: a box at the top of both layouts (typing anywhere in the menu starts a search). Results
  are pages and sources to open, then each section with matching settings (page, section, label or
  description; every word must appear), drawn with the same rows so they can be changed there. A
  table (alert routes) shows whole. The app's sidebar has the same search (`settings_ui::search`).
- Tests: `-Dprism.menu.debug=true` logs every clickable rectangle when the layout changes; `tests/run.sh`
  clicks them in the stand-in game.

## Game data (`prism.core.game`)

- `GameData` reads the game with reflection into immutable snapshots (`prism.api.game`). Members are
  looked up by key in `Names`, which has each one's MCP (Lunar), SRG (Forge) and vanilla name; methods
  are matched by name and descriptor, since vanilla reuses short names. Anything that can't be read is
  logged once and returns null or empty instead of breaking plugins.
- `Names.java` is generated: list members in `tools/game-names/names.txt` (MCP names) and run
  `gen.py` with the MCP 1.8.9 mappings. `Verify.java` checks every vanilla name against a real client
  jar; `VanillaCheck.java` builds a world out of the real vanilla classes and runs `GameData` on it.
- Snapshots are read on the client thread only (`GameImpl` throws elsewhere), so the game never
  changes underneath a read. `World.blockAt` reads when called (same rule), and only from the world
  the snapshot came from; after a world change it returns air.

## Clients (`prism.core.game.Remap`)

- Code names a game member by its MCP and SRG names (`Remap.member(mappings, "getMinecraft", "func_71410_x")`)
  and a game class by its MCP name. `Remap` returns the MCP name on Lunar, the SRG name on Forge and
  vanilla's obfuscated name on vanilla, from `Vanilla.java`.
- `Vanilla.java` is generated by `tools/game-names/vanilla.py`: it finds every SRG member and game
  class named in the core's sources and looks them up in the MCP 1.8.9 mappings. Run it after naming
  a new member or class. It also maps vanilla packet classes back to their MCP names, so
  `PacketEvent.name()` is `S02PacketChat` on every client.
- Tested on the real clients: vanilla 1.8.9 (Java 8 and 21) and Forge 11.15.1.2318 (Java 8), joined
  to `tests/vanilla/server.py`, a tiny stand-in server.

## Next steps (not built yet)

- Code signing.

## HUD pieces (`prism.core.menu.HudService`, `HudEditor`)

- Plugins add pieces with `ctx.hud().add(...)`; Prism draws them after the game's HUD (the overlay
  event), skipped while F1 or F3 is on. Each piece is measured, placed and scaled by Prism, then drawn
  through a `Canvas` that moves and scales every call by hand (no GL matrix), so text is rasterised at
  its final size and stays sharp.
- Places live in `config/prism.hud.json` (`<plugin>/<piece>` → anchor, distance in from it, scale,
  shown), only for pieces the player changed. A dropped piece is anchored to the third of the screen
  its middle is in, so it keeps its corner or edge when the window size changes.
- The HUD editor is the same generated screen class as the menu, showing another view. Pieces with
  nothing to show draw sample content (`example = true`); dragging snaps to the screen's margins and
  middle and to other pieces.

## Alerts (`AlertService`)

- Each plugin declares kinds with `ctx.alerts().kind(...)`. Their routes are toggles in the plugin's
  settings section `alerts`, made as a table (`columns` in the schema: Card, Chat, Sound, Party chat;
  toggles come row by row, labelled "Kind: Column"). The menu and the app draw it as a grid.
- Cards are one core HUD piece (`prism/cards`). Alerts about the same player join one card (parts
  sorted by priority). At most "On screen" cards show; the rest wait, highest priority first, and
  their time starts when they show.
- Chat uses the nearest of chat's 16 colours. Sounds go through the game's own `SoundHandler`
  (one per burst). Party chat is queued and sent with `/pc`, at least 1.5 s apart.

## Sources and keys (`SourceService`)

- Plugins declare web sources (id, label, host, where the key goes, a test path); Hypixel is built in.
  Requests run on "Prism Web" threads over HTTPS to the declared host only (no redirects), with the
  key added by the core, so plugins aren't handed keys (they run in the game's JVM, so this is a
  guard against mistakes, not against a hostile plugin). Built-in source ids are bound to their hosts.
- Keys live in `config/prism.sources.json` as `dpapi:<base64>`: DPAPI for the Windows user, through
  the agent's `Native.crypt0` in the game and `native/shared/secret.rs` in the app (`plain:` only off
  Windows, for tests). `off` lists sources the player turned off.
- The core writes `config/prism.sources.state.json` (declared sources, users, whether a key is set,
  the last test) for the app, and reloads the keys file when the app changes it, testing new keys.
  App buttons are `config/actions/prism.sources@test` and `@test.<id>`.
- Hypixel: `RateLimit-Remaining`/`-Reset` from every answer; requests stop 3 short of the limit and
  after a 429 until the reset; a 403 marks the key refused until it's replaced.


## Built-in categories (`builtins/`, `PluginManager.loadBuiltins`)

- Each category (Stats first) is an ordinary plugin built against the public API only, in its own
  Gradle project. The core jar carries it as `builtin/<name>.plugin` (not `.jar`, so the shadow
  plugin leaves it packed), copies it to the cache and opens it before the plugins folder.
- A built-in can be turned off but not removed, updates with Prism, and owns its id: a jar in the
  plugins folder with the same id is refused. The menu and the app list built-ins under
  "Built-in", above "Plugins".

## Hypixel Mod API (`HypixelService`)

- On hypixel.net Prism registers the `hypixel:` plugin channels like the official mod, then
  subscribes to `hyevent:location` (packet v1). Answers are read from `S3FPacketCustomPayload`
  (on a copy of its buffer, so the game still sees it) and sent with `C17PacketCustomPayload`,
  both found by their field and constructor types, so no names are needed.
- `party()` asks `hypixel:party_info` (v2) and waits up to 5 s.

## Tab list (`TabService`, `prism.core.game.TabRenderer`)

- A cancelable hook at the head of `GuiPlayerTabOverlay.renderPlayerlist`. While some plugin
  column has a cell, Prism draws the whole tab list the way 1.8.9 does (header, faces, the game's
  own `getPlayerName`, scoreboard values, ping, footer), adding the columns and a heading row
  between names and ping, and the plugin sort inside each team. Otherwise the game draws it.
- If drawing ever fails, Prism logs it once and leaves the tab list to the game from then on.

## Name tags (`NametagService`, `prism.core.game.NametagRenderer`)

- A hook at the end of `Render.renderLivingLabel`: when the label just drawn is a player's name
  (their display name), Prism calls `renderLivingLabel` again for each plugin line, one row
  higher (the font height × 1.15 at the label scale, as `RenderPlayer` steps over the score). The
  game's own checks (distance, sneaking, invisibility, teams) already ran for the name.
- Lunar draws names its own way, so that hook never sees them. At the end of the world pass (the
  `world` hook, before the hand) every other player whose lines weren't drawn that frame gets them
  through `renderLivingLabel`, at the name's spot: the player's position, a row up when the score
  under the name shows (within 10 blocks). Sneaking and invisible players are skipped, as the game
  hides their names. `prism.log` says which way was used.

## Windows (`prism.core.menu.PanelScreen`)

- Plugins' `Panel`s show on the menu's generated screen class, one at a time, opened a tick later
  (after the chat screen closes). Content is drawn through the HUD `Canvas`, clipped and scrolled.
- On light themes the canvas swaps chat colours that vanish on white (§f, §e, §a, §b, §7) for
  their darker twins. Symbols past Latin-1 that Hypixel uses (✫ ✪ ⚝ ★ ❤ ✔ ✖ ♔) are drawn into the
  font atlas's unused slots, from a system font when Inter lacks them.
