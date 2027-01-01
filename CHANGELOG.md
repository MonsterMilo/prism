# Changelog

Each version's section becomes its GitHub Release notes, and the app shows them under "What's new".
Keep each line short and about what changes for players or plugin authors. Changes waiting for the
next release go under "Unreleased" (main only releases when the version changes).

## 1.3.0
- Stats: new Ping column for the tab list (Bed Wars, Duels, SkyWars), under Player when you add columns; needs no key
- Sniper finder: also warns when an Urchin-tagged cheater leaves a lobby and lands on your mode and map ("Cheaters too")
- Sniper finder: players Aurora tags as snipers are added from every Bed Wars lobby, not only the ones you're in
- Sniper finder: /sniper says when the Sniper finder is off instead of showing everyone as offline
- Sniper finder: snipers seen in a Bed Wars lobby stay online in your list even if they hide their status
- Sniper finder: /sniper clear keeps shared snipers you've met in a game
- Auto Dodge: Tagged players also leaves for Tricklist's Boosted and Botter tags
- Blacklist Tags: tags in tab are real icons now instead of letters, with each blacklist's own icon and colour when it sends one
- Tab list: Player heads and Ping stay off in Visuals when another plugin hides them for a while
- For plugin authors: `TabList.header` (lines above the players) and `TabList.title` (text left of the column headings), `TabList.icons` (small icons after a name)
- Sniper score: disconnects are worth a bit less (4 points per % instead of 5) and count from 40 final deaths (was 20), so fewer normal players get marked
- Blacklist Tags: /tag also works on players who left, up to 2 hours after you last saw them in a game

## 1.2.0
- Sniper finder: warnings say "likely in your game"
- Sniper finder: hears live when listed snipers join or leave a Bed Wars lobby, and checks the ones who just left first
- Plugin API: `TabList.rows()` shows only the players and lines a plugin picks; `Game.belowNames()` reads the numbers under names; `Game.tabEntry()` finds one player in a long tab list
- Plugin API: after `Controls.selectSlot()`, `player()` shows the new slot right away

## 1.1.1
- Bug reports: the client report no longer counts a hook twice after the game reloads its main class
- Pregame: Party counter says when a nick leaves the lobby (new "Nick leaves" toggle, on)
- Visuals: new Tab list section: hide ads, the game stats line or lines with your own words; player heads, ping and background opacity
- Plugin API: `TabList.heads()`, `ping()` and `opacity()`

## 1.1.0
- Pregame: new Auto requeue section (off): queues the same Bed Wars mode when your bed breaks (after you respawn, first 3 minutes) and/or when the game ends; Smart stays for nicks and strong players; only your party's leader requeues; [Not this game] at the start, /autorequeue
- Auto requeue and Auto Dodge: Map list queues a random map from Map Queue's list (needs Map Queue 1.1.1); Auto Dodge never picks the map you dodged unless it's the only one
- Plugin API: Commands.run() runs another plugin's command; StatsRequest asks Stats for a player's stars and FKDRs
- Sniper finder: players who keep showing offline are checked less often, so snipers who play get checked every few minutes
- Sniper finder: learns the hours and modes each sniper plays, and checks the usual ones first in your pregame
- Sniper finder: never warns about your party or people you often party with
- Sniper finder: listed snipers in your Bed Wars lobby's tab count as online, even if they hide their status
- Sniper finder: new "Scan lobbies" option adds Aurora-tagged snipers seen in Bed Wars lobbies
- Plugin API: `TagsScan` asks Blacklist Tags which of up to 100 players Aurora tags
- Sniper finder: "No snipers found" still shows until 2 seconds before the start

## 1.0.0
- Cheat checks: fixed the game freezing (and crashing) when a player flagged, mostly while watching replays
- Plugin API: `ChatReceiveEvent.byPrism()` tells when a chat line is the server showing what Prism or a plugin sent (like an auto `/pc` line), not something you typed
- Pregame: tagged party members no longer trigger Auto Dodge or get added to your snipers
- Auto Dodge: any party member can dodge, not just the leader (/l takes the whole party)
- Sniper finder: no "No snipers found" in the last 5 seconds before the start or in game
- Pregame: Auto Dodge on tagged players also covers "Hacker or Sniper"
- Pregame: a player who talked in your last lobby no longer makes you dodge the next one
- Pregame: /sniper list counts online players right; /sniper add says when the lookup failed instead of "No player named"
- Blacklist Tags: only in Bed Wars, Duels and SkyWars games (not SkyBlock, Pit or Housing)
- Blacklist Tags: no 5 s wait when your Hypixel key is refused; lookups waiting when you turn it off finish
- Stats: watched replays no longer count in your session
- Nicks: auto block skips nicks when your party is bigger than a team; a TrickAPI retry asks only TrickAPI
- Cheat checks: [WDR] no longer eats your next menu (the shop) after a report that didn't go; a waiting report says when the game ended it
- Cheat checks: points scored while the server lags don't count; a small Displace no longer mutes Kill Aura
- Cheat checks: "Fast Mine" and "Auto Block" (your settings stay)
- Shorter text in Pregame, Nicks, Blacklist Tags, Stats and Cheat checks; key hints all point to Sources and keys
- Sources: a "too many requests" answer with a decimal wait (like Discord's) now waits that long, not a minute
- Plugin API: Button.of needs a command that starts with /
- Plugins: the log warns when a plugin's command or alias is a server command like /p
- Plugins: an icon PNG too big to use is refused before it's loaded
- Plugin API: Scheduler.Task is a Subscription; TagsRequest, PlayerTaggedEvent and PregameEvent may still change
- Plugin guide: covers Tab completion, live picks, alert buttons, keyRefused, Controls, TagsRequest and server command names; says plugins have full access
- /prism plugins: says "No other plugins yet" under the built-in list
- Get plugins in game: catalog entries are checked as strictly as in the app
- Sniper finder: saves its list at world changes instead of every 30 seconds, so no hitch mid-game
- Alert cards: waiting cards that went stale are dropped, and at most 20 wait
- Start with Prism: works with a Windows user name in other alphabets when Windows has a short name for it, else says to use Inject
- App: Reload no longer spins forever when the old Prism stays loaded in the game
- Bug reports: the Windows profile folder name is taken out too, in any case
- Helpers: the emerald timer no longer keeps the last game's Emerald III time
- Helpers: Team status keeps showing "DC" and "out" after a teammate leaves the tab list
- HUD editor: Reset all asks "Sure?" first, like the menu's Reset
- Menu: holding Backspace or a letter repeats while typing, and held arrows keep nudging in the HUD editor
- Menu: typing in Get plugins (Drawer layout) no longer starts a hidden search
- Menu: clicking elsewhere stops waiting for a key, and AltGr or dead keys no longer unbind it
- Stats: 3100+ stars show Hypixel's ✥
- Menu: page names fit the sidebar at GUI scale 3 and 4, and the window uses more of small screens
- App: each page and setup step opens at its own scroll position, not the last page's
- App: folded sections show their description, like the menu
- Shorter, plainer text in the app and on Visuals ("Chat heads" everywhere, "Saves instantly")
- README: built-in features list and privacy notes are up to date

## 0.53.0
- Plugins have their own icons in the menu and the app: built-ins got theirs, other plugins pick one of 51 with `icon=<name>` in plugin.properties, or ship a PNG (`icon=icon.png`)
- The app's sidebar shows each plugin's icon, with its on/off dot on the right
- Stats: columns and name tag stats in 15 more games (Murder Mystery, Mega Walls, UHC, Speed UHC, Blitz, Pit, Wool Games, Build Battle, TNT Games, Smash Heroes, Arena Brawl, Quakecraft, Paintball, Cops and Crims, Warlords); Other games section, on
- Pregame: says "Likely no party of N already here" when nobody in the lobby before you looks like a full party (from the order players joined; No full party there switch, on)
- Cheat checks: no flags while the server lags (Pause in server lag, on)
- Blacklist Tags: Antisniper's blacklist as a list (Hacker or Sniper), with an Antisniper key
- Party chat: new Game stats switch says your party's kills, finals, beds and deaths when a Bed Wars game ends
- Pregame: whoever talks is looked up on your blacklists too; their tags go at the end of their stats line (also with Stats when players talk off, for Auto Dodge), and they aren't looked up again when the game starts
- Auto Dodge: new Tagged players switch dodges when someone who talks is tagged as a sniper, cheater, booster or botting (not Replays Needed, Caution and the like)
- /player: shows the player's blacklist tags
- Plugin API: TagsRequest asks Blacklist Tags about a player who isn't in tab
- Tab completes Prism commands in chat: /pri → /prism, then its subcommands, plugins and setting keys; player names where a command takes one
- Cheat checks: a [WDR] button on each flag line reports the player to Hypixel and submits its report menu for you (once you stand still for a second; once per player per game)
- Plugin API: Command.Builder.completes() for Tab suggestions; Alert.buttons() puts buttons on an alert's chat line
- Auto Dodge: no longer stops after 10 dodges in 15 minutes
- Auto Dodge: plays a sound once you've left the lobby (Dodge row in Pregame's Alerts table: Sound, Card or Chat)
- Stats when players talk: Hypixel's red lines like "Usage: /party chat <message>" no longer count as a player named Usage
- /player: also shows the other Bed Wars tab columns you picked, like a Monthly row under the modes and the player's guild
- Cheat checks: Kill Aura and KB Displace no longer both flag the same hits (after one flags, the other waits 3 seconds)
- Cheat checks: AutoClutch no longer flags a fast look down after a knock, or climbing a wall with blocks while hit
- TrickAPI: Nicks and Blacklist Tags now take turns on your key (one request every 10 s), so they no longer get "rate limited" at game start
- TrickAPI: a key without nick lookup access is no longer asked for nick lookups again and again
- Sources: "rate limited" clears by itself once the source answers again, and Prism waits as long as the source says before asking again
- Plugin API: `Source.spacing(ms)` and `Source.turnIn()` for keys that allow one request every few seconds

## 0.52.0
- Stats: when Hypixel refuses your key (expired), tab stats come from Aurora instead of going blank
- Shop Helper: tints follow your resources while the shop is open (a teammate's drop, a kill's loot), not what Hypixel wrote when it opened
- Plugin API: Section.livePicks() and Setting.options(): picks whose options change while playing (like your party members)
- The start line now says Prism loaded too: "Loaded Prism 0.52.0 with Map Queue, Nick Roller"
- Plugin API: Controls.useItem() said false for items that don't change when used (like the Teleport Stick) although the use was sent. It now says true

## 0.51.0
- Plugin API: Game.controls() turns the camera smoothly, picks a hotbar slot, uses the held item, clicks an entity, and keeps a server menu off the screen to read and click (for helpers the player starts, like /req)
- Plugin API: a source whose key goes in the path takes a whole pasted link on its site (like a Discord webhook link) and uses the part where {key} is
- App: Get plugins, Log and Report a bug sit below a line, apart from the scrolling list, which fades out at the bottom when there's more

## 0.50.0
- Nicks: auto block says "Auto-blocked X" in chat with an Unblock button, instead of the action bar; Hypixel's own block lines stay hidden
- Nicks: /unblock <name> unblocks someone quietly, and auto block leaves them alone for a day
- Plugin API: Game.chat and Game.say take buttons (prism.api.chat.Button) that run a command when clicked
- Plugin API: Item.pages() gives a book's pages
- Snipers: players you add with /sniper add are checked before the rest for the rest of that session
- Stats: replays show the players' stats again (their names end in a hidden colour code, so the name lookup missed them); people watching ([Viewer] in tab) get none
- Nicks: the hidden /block list isn't sent while you watch a replay (replays answer "Command not supported!")
- Fix: the menu key and /prism stopped opening the menu after a while on some clients (something else reloaded the game's main class, which took Prism's tick hook out); Prism now notices and puts its hooks back
- Menu: the log says whether the menu key and /prism opened the menu, and what was in the way if not (for bug reports)

## 0.49.0
- Visuals: Mute lobby sounds silences the server's sounds in main lobbies (off by default)
- Snipers: /sniper list has pages; /sniper 2 shows the next 12

## 0.48.0
- Sniper finder: also checks snipers who were online outside Bed Wars, keeps checking until the game starts, and checks again whenever someone joins your lobby

## 0.47.0
- App: settings that need a switch that's off show greyed out again, instead of leaving an empty gap
- Snipers: now a section of the Pregame page (Sniper finder, Say when none); your list carries over, but turn it on again there
- Snipers: /sniper clear asks you to confirm, and keeps the snipers from Urchin's list

## 0.46.0
- Snipers: adds every player Urchin tags as a sniper (from Prism's shared list, no key needed) and drops them when Urchin removes the tag
- Snipers: only sniper tags (Sniper, Possible Sniper, Legit Sniper) seen in your games add players now; players you add with /sniper add always stay

## 0.45.0
- Snipers (new page, off by default): keeps a list of snipers from your games and warns when one may be in your Bed Wars pregame (same mode and map), after Auto Dodge has had its say; /sniper add, remove, list
- Plugins: PlayerTaggedEvent (Blacklist Tags marked a player) and PregameEvent (Pregame kept or dodged your lobby)

## 0.44.0
- Cheat checks: a row of blocks spammed in front of someone no longer flags Auto Block-In
- Bug reports: the client report no longer counts hooks a client doesn't need as missing
- Plugins: a jar you drop in yourself (not from the catalog) starts off until you turn it on
- Nicks: your Denicker key is sent in a header, so it no longer shows in web addresses
- Anticheat: the checks run on their own thread, so they never hold up the game's connection
- Name tags: drawn with less work per frame
- Plugin API: packet events cost nothing when no plugin listens
- App: updates only install when signed by Prism's own publisher, once it has one
- Anticheat: every check has tests for a cheat and a legit player, run on every build

## 0.43.0
- Nicks: looks nicks up in Bedlify and TrickAPI too, each with your own key; the newest record wins
- Nicks and Blacklist Tags: add your own sources by pasting a URL under the built-in ones
- Nicks: Auto block nicks blocks unnamed nicks on other teams, so the block list can name them, and unblocks them once named
- Nicks: no Nick named alert for someone in your party
- Pregame: a nicked teammate no longer counts as a nick, so Auto Dodge won't dodge your own party
- Name tags: no lines above players whose name the game hides (everyone in a Hypixel game) on Badlion and vanilla
- Name tags: lines above names are drawn by Prism itself, so Badlion's badge no longer lands on top of them
- Stats: up to 10 tab columns (was 6), and no bold numbers
- Tab: health is green, then yellow from 12 and red from 5
- Anticheat: never flags spectators, and in replays only flags at 1.0x while playing
- Anticheat: falling through a cobweb no longer flags Stasis or Timer
- Menu: long source lists fold away under Show
- Bug reports: `/prism clientreport` saves how your client changed the game code Prism hooks, and Report a bug sends it

## 0.42.1
- App: client logos are built in, so Lunar, Badlion and Minecraft show theirs right away
- Menu: no more short freeze the first time it opens; its text is drawn ahead in the background

## 0.42.0
- Blacklist Tags: Zumo, Aubrey, Winstreak and Caramel, each with your own key (paste it in Sources and keys)
- Blacklist Tags: tagged players' tags are kept for 2 hours, also after a restart; untagged players are looked up again each game
- App: Start with Prism opens Lunar Client or Badlion Client with Prism loaded from the game's start, for when injecting fails
- App: games show the client's name and logo (Badlion Client, Lunar Client, Minecraft) with the version underneath; Badlion counts as 1.8.9, so auto-inject works for it
- Hooks: a class that turns down Prism's hooks is tried again with its frames worked out again, and one hook that breaks a class no longer takes the class's other hooks with it
- Lunar: the crosshair could turn into a white box after lines above names were drawn; the game now sets its texture again afterwards
- Plugins: a source's key can go inside the path with `key("{key}")`

## 0.41.0
- Chat tabs: switching back to All no longer freezes for a moment on a long chat (it puts back the newest 300 messages)
- Blacklist Tags: hover the "is tagged" line to see each tag's reason
- Blacklist Tags: the party chat line lists every tag and all its sources
- Stats: "In replays" (off by default) shows stat columns in the tab list while watching a Hypixel replay
- Team hitboxes are on by default (they show when hitboxes are on with F3+B)
- "Hide tab ads" takes out MC.HYPIXEL.NET as well as STORE.HYPIXEL.NET, in lobbies too
- Loaded while in a lobby: no stats or tag lookups there (the lobby's sidebar looked like a game's)
- Badlion: the chest menu hooks are placed (a name was missing); Hypixel's China address counts as Hypixel
- Plugins: `TabList.hideHeaderLines` and `Sidebar.lobby()`

## 0.40.0
- Report a bug: a small link under Log in the app sends a note and Prism's logs (keys taken out) to Prism's maker
- Settings that need a switch are greyed out while it's off (Auto Dodge, Nicks' sources, Stats in tab and above names)
- A source on a plugin's page has no switch of its own: turn it on or off in Sources and keys
- Chat tabs sit on the line you type in, so they never cover chat (Lunar too); they step aside while you type a long line
- Chat heads: the line's background is wide enough for the face
- `/score <player>` shows where a player's sniper score comes from
- Sniper rows are orange (dark orange from 150), so they don't clash with red stat cells
- Tab stats: the dark top colours (dark purple, dark red) are bold so they read on the dark background
- Auto Dodge: renamed "Lobby already had players" and "Party didn't all get in"; it stops for a while after 10 dodges in 15 minutes
- Classic is the default theme (menu, app and website)
- Opening the app again brings up the one already running (only Prism's own window)
- Plugins: `Setting.needs(toggle)`, `Setting.needs(source)`, `Setting.active()`

## 0.39.1
- Menu icons are drawn smooth at every GUI scale
- Sniper score: the first 15% of final deaths with no cause are free (was 5%); normal players sit around 10-15%, so far fewer red rows

## 0.39.0
- Plugin settings can be laid out as tiles or compact rows; Anticheat's checks are tiles now
- Hover a tile or compact row to see what it does
- Choices with many options have their arrows in their own buttons
- Menu sidebar: an icon per page and lines between groups
- More room under section descriptions
- Stats without a Hypixel key come from Aurora, which can be out of date; adding a key looks everyone up again
- Visuals: Hide store ad (on) takes STORE.HYPIXEL.NET out of the tab list
- Team hitboxes: arrows take their shooter's team colour
- Helpers' action bar line stays over the server's (+tokens and similar)
- No sound when a trap's Mining Fatigue runs out
- Lunar: shop helper tints and hotbar slide try another way in; the log says what Lunar's code calls when a hook can't fit
- Plugins: `Section.layout(...)`, `TabList.hideFooterLines(...)`

## 0.38.2
- Sniper score: account signs count 1.5x under 100 stars (still not red on their own)

## 0.38.1
- Sniper score: a new or low-level account no longer turns red on its own; those signs only add to a tag or disconnects

## 0.38.0
- Helpers: timers sit under the tab list's footer and the status line is in the action bar, instead of boxes on screen
- Helpers: no effect timers while you're spectating or waiting to respawn
- Monthly columns are headed MFKDR, MWLR, MFinals, MWins, MBeds and MGames
- Disconnects count for less in the sniper score: only above 5% of final deaths, 5 points per % (15% alone is light red)
- Off by default for new settings: Event timers, Team upgrades, Team status, Middle-click in shops, Party leaves, Stats when players talk, Short channel names, Chat heads, Hotbar slide, Team hitboxes, Block list, Labels above names, Icons above names, Disconnects at game start
- Chat heads only show as an option where they can work (not on Lunar)
- Chat tabs are see-through, like the chat box
- Plugins: `tab().footer(text)`, `visuals().actionBar(() -> text)`, `chatBox().headsAvailable()`

## 0.37.2
- Chat tabs are just All, Party and Guild (Game and DMs are gone; everything is in All)

## 0.37.1
- Chat tabs: All brings every message back after picking a tab (it didn't on Lunar)
- Party tab only shows party chat and party notices, not every line that says "party"; "Party »" chat from other servers counts too

## 0.37.0
- Updates are signed: the app only installs a new Prism.exe signed by Prism's release key
- Get plugins skips catalog entries with odd repo names or download links, and ones that reuse a built-in's name

## 0.36.0
Fixes from a full review of Prism.
- Your own name counts while you're nicked (teammates, party, Pregame, Anticheat)
- Smoother frames: game data read once per tick, Pregame stops reading the tab list once the game starts
- Less memory over long sessions (stats, guilds, nicks, tags and anticheat lists are trimmed)
- Lines above names follow the server's hidden name tags
- Anticheat only runs in Bed Wars games and replays
- Helpers: right timers in Rush, Ultimate, Castle and other modes; no old timers after a game; the shop helper only in Bed Wars; Magic Milk starts when you drink it
- Auto Dodge only dodges when you lead the party (or are alone)
- Keys only go to each source's own site; sources marked "sent unencrypted" when they use http
- A plugin's chat filters, faces and visuals go away when it's turned off, and a broken one can't break chat
- Alert cards get short tags ("Teammate got a final kill"); party alerts fit the game's 100-character limit
- Menu descriptions wrap instead of being cut off; the HUD editor's bar no longer covers your pieces
- /prism settings shows sections, On/Off, and each key on hover
- "Couldn't get stats" says why (key refused, rate limited)
- App: the sidebar scrolls; Get plugins and Log always show
- App: a game shows why Prism couldn't start, and 32-bit or admin games say what to do
- App: Log page has a Game and an App tab; app.log no longer holds your Windows user name
- App: a crash or a window that can't open is written to app.log; keys pasted before "Skip setup" are kept

## 0.35.0
- One chat style for all of Prism: every line starts with [Prism], with "Prism" in a smooth aqua-blue-pink gradient
- Grey sentences with colour only on names and values; player names always in their team colour
- Lists (/check, /prism settings, help) get a title, a rule and rows
- Plugins: `game().say(...)`, `game().name(player)` and `prism.api.chat.Style` give the same look

## 0.34.2
- Disconnects at game start also lists anyone who left 5% or more of their games, even if they aren't otherwise risky

## 0.34.1
- Blacklist Tags: "Disconnects at game start" shows each risky player's share of final deaths that were disconnects when a game starts (numbers on hover)

## 0.34.0
- First-run setup in the app: add your keys (Hypixel, Urchin, Aurora), then pick which built-ins stay on; plugins to add show up here once there are some
- Skip it anytime; Prism > Run setup brings it back

## 0.33.0
- New built-in category, Visuals
- Chat tabs over the chat box (Game, Party, Guild, DMs; pick several), with a dot when a hidden tab gets a message
- Chat search: the Search tab shows only lines with what you type
- Chat heads: player faces before their messages
- Chat cleaner: shorter channel names (P >, G >, F >; names stay clickable), lobby joins and ads hidden, optional gg hiding and white chat
- Hotbar slide: the selection box slides between slots
- Team hitboxes: hitboxes (F3+B) in each player's team colour
- Plugin API: `game().chatBox()` (filters, faces, typed text), `game().visuals()`, chat screen events, `ChatReceiveEvent.edit(...)`

## 0.32.1
- Stats: monthly columns now cover the last 30 days, or this month from the 1st (Stats > Monthly stats > Period)

## 0.32.0
- New built-in category, Helpers, for your Bed Wars games (all read from what the server shows)
- Game timers piece: next diamond and emerald with their tier, when beds go, Sudden Death and the game end
- Status strip above your hotbar: your team's traps in order, team upgrades, effect timers (Speed, Jump Boost, Invisibility, Mining Fatigue, Magic Milk) and teammates respawning, out or disconnected
- Alerts when a teammate gets a final kill or breaks a bed, and a sound 5s before an effect runs out
- Shop helper: dims what you can't afford, marks what you have, and left clicks become middle clicks so items never land on your cursor
- Blacklist Tags: the sniper score only counts disconnects above 3% of a player's final deaths, so normal lag no longer adds points
- Plugin API: `LocalPlayer.effects()`, `game().container()`, ContainerDrawEvent (tint slots) and ContainerClickEvent (cancel or change clicks)

## 0.31.0
- Stats: monthly tab columns (FKDR, WLR, finals, wins, beds, games over the last 28 days), from your Aurora key (10 players per lookup) or Urchin key
- Stats: add the keys in Stats > Monthly stats; the columns ask before they're added

## 0.30.2
- Sources and keys: each card says which plugins use it
- Nicks: in pregame, someone who talks with a name that isn't an account is called a nick and looked up
- Once a nick is named, Stats and Blacklist Tags look up the real player (once) and show it on the nick's row
- Plugin API: NickNamedEvent, posted when Nicks finds who a nick is
- Pregame: fixed every player joining being called a nick
- Pregame: fixed Auto Dodge missing open queues (players already in the lobby when you join)
- Chat lines with colour codes inside the text (like pregame chat) are now read right, so pregame stats show up
- Anticheat: Timer no longer flags someone standing still on the very edge of a block

## 0.30.1
- Sources and keys: shorter cards, with Hypixel and Mojang at the top

## 0.30.0
- New built-in category, Anticheat: flags cheaters in your Bed Wars games and in /replay, with the reason when you hover the line
- 16 checks, each with its own switch: Eagle, Scaffold, FastMine, Auto Tool, No Break Delay, Timer, Stasis, KB Displace, Kill Aura, Anti Fireball, AutoBlock, Auto Block-Hit, Auto Defend, Auto Clutch, Auto Block-In, Jump Reset
- Teammates and your party are never flagged in a game; Ultimate, Rush, Lucky, Armed and Swap modes are left out
- Flags come as a chat line, a card and a sound; party chat too if you turn it on (Alerts table)
- /check <player> shows a player's scores on every check
- Lobby is now called Pregame (settings kept)
- Plugins: `Alert.hover(...)` and `game().chat(line, hover)` for text shown when hovering a chat line

## 0.29.1
- Lobby: Auto Dodge is off by default

## 0.29.0
- New built-in category, Lobby: says when a party joins or leaves your Bed Wars lobby and how big it is, and when a nick joins
- Auto Dodge, each trigger with its own switch (all off by default): parties (2+, 3+ or 4+), nicks in the lobby, an open queue, or your party getting split; /l or /limbo, retries through Hypixel's cooldown, never in the last 2 seconds
- /parties shows the parties in your lobby
- Party chat notices for dodges and "Found a game after 3 dodges" (off by default)

## 0.28.3
- Blacklist Tags: disconnects count from 20 final deaths and 3 disconnects, by share and number (7 per %, up to 140, plus 1 per 20, up to 50)

## 0.28.2
- Nicks: each key sits above the settings that use it, with a gap before it
- Blacklist Tags: disconnects count more (7 points per %, up to 140)

## 0.28.1
- Blacklist Tags: the sniper score shades the player's row red instead of changing their name colour
- Tag icons without brackets; Xadia's Hacker tag gets its own icon
- You and your party are never looked up
- Lines above names are dim behind walls, like the game's own names
- Every Prism chat line starts with a ✦
- Reset button on each plugin's page (menu and app): settings back to defaults, keys stay
- Nicks: lookups are reused instead of asked again each lobby
- Nicks: Submit to Denicker sends nicks named from skins and numbers (if your key can add nicks)
- Plugins: `tab().rowColor()` replaces `tab().nameColor()`

## 0.28.0
- Blacklist Tags: who in your game is on Urchin, Aurora, Tricklist or Xadia, from your own keys (Aurora works without one)
- Tag icons in tab and above names, and an alert when a tagged player is in your game
- Sniper score: names turn light red from 50 and dark red from 150 (tags, new or hidden accounts, leaving games)
- Checked tags only: leaves out automatic and unconfirmed tags
- /tag <player> <reason> tags a sniper on Urchin
- Only real players are looked up: nicks and NPCs are skipped
- Key boxes in Blacklist Tags and Nicks: the same keys as on Sources and keys
- Plugins can colour names in tab, show a source's key box in their settings, and share Hypixel player lookups

## 0.27.1
- Nicks: block list. Prism keeps track of who you've blocked and checks your block list now and then without showing it in chat. When a nick you blocked shows up under their real name, it tells you who they were. If several change at once, it says so.
- The app now lists Nicks under Built-in

## 0.27.0
- Nicks: nicked players get [NICK] in tab and above their name, or their real name once found
- Skin check (on by default): names nicks who kept their own skin, no key needed
- External sources: Number denicker (Aurora key) names nicks from their kill and bed numbers; Denicker API (key) looks them up
- Alerts when a nick is spotted or named (card, chat, sound or party chat)
- Plugins can label names in tab, read players' skins, and use http APIs

## 0.26.0
- Stats: the tab columns are an example tab list: drag columns into order, x takes one out, + Add for more
- New columns from the same lookup: network level, karma, achievement points, quests, first login, ranks gifted
- Guild column (asks first: it needs one more lookup per player)
- SkyWars stats in the tab list and above names
- Duels and SkyWars settings are folded away under Show
- Stats for: Overall by default
- Each player is looked up once per session
- Plugins can add columns settings and fold sections

## 0.25.0
- Stats: Duels stats in the tab list and above names (title, WLR, wins, winstreak; pick your own)
- /session: this session's Bed Wars and Duels games, with a graph for each; /session reset starts over
- Sessions count your games from chat, with no requests; they end when you log out for 5 minutes
- Plugins get title events and can draw graphs

## 0.24.0
- Stats above names now show on Lunar
- Stats: tab columns and name tag stats are picked from one row of chips, in the order you click them
- Stats only show in games (no lobby option)
- Long lists in the menu open a dropdown; the < and > arrows step back and forward
- Plugins can add picks settings (several options, in order)

## 0.23.1
- Updating the app no longer leaves the old window open on "Downloading"

## 0.23.0
- Stats above players' names (stars and FKDR by default; pick up to three)
- Pregame: the first time someone talks, their stats show in chat (names are hidden in tab until the game starts)
- /player <name>: a window with their Bed Wars stats for each mode; /player party and /player guild [name] too
- Hypixel's star symbols and ❤ show in Prism's menu font; dim chat colours stay readable on light themes
- Plugins can add lines above name tags and open windows of their own

## 0.22.0
- Stats: Bed Wars stats in the tab list from your Hypixel key (stars, FKDR, WLR and more)
- Pick up to six columns and their order, this mode or overall, with Hypixel's prestige colours
- Teams in the tab list sort by strength (Index, or any stat you pick)
- Built-in categories: Prism's own features show under Built-in; they can be turned off and update with Prism
- Prism knows which Hypixel game and mode you're in, through Hypixel's Mod API
- Plugins can add tab list columns and read Hypixel's location and your party

## 0.21.0
- Search settings: a box at the top of the in-game menu and the app finds any setting, page or source
- Change settings right in the results; in the menu, just start typing to search
- Esc clears the search; Ctrl+F jumps to it in the app

## 0.20.0
- Sources and keys: paste your API keys once (Hypixel and others), in the app or the in-game menu
- Keys are encrypted for your Windows account and only sent to each source's own site, never to plugins
- Each source shows whether its key works, with Test and Test all, and can be turned off
- Plugins can use web sources with your keys; Prism keeps every plugin within Hypixel's rate limit together
- Ctrl+V pastes into text boxes in the in-game menu

## 0.19.0
- Alert cards: plugins' alerts show as cards in your theme, one card per player
- Each plugin's page has an Alerts table: pick card, chat, sound or party chat for each alert
- Prism page > Alert cards: style (Normal or Compact), how many show at once, how long, and a Test button
- Plugins can send alerts; the example plugin alerts when you join a server

## 0.18.0
- HUD editor: drag Prism's and plugins' HUD pieces anywhere, scroll to resize, right-click to hide
- Pieces snap to the screen's edges and middle and to each other, and stay put when the window resizes
- Open it from the Prism page (Edit HUD), with `/prism hud`, or with a key you pick
- Plugins can add HUD pieces with smooth text and rounded shapes that match your menu theme
- HUD pieces hide while F1 or F3 is on

## 0.17.1
- Sharper outlines in the app at 125% and 150% Windows scaling

## 0.17.0
- A new look for the app, matching the in-game menu: a sidebar with Home, Prism, each plugin, Get plugins and Log
- The app uses the menu's theme (Frost, Classic, Neon, Midnight, Cozy or Mono) and its font
- Each plugin has its own page: on/off, settings, update and remove
- Get plugins in the app shows what's installed, what has an update, and what needs a newer Prism
- News (installed, updated, errors) slides in at the bottom corner
- The window has Prism's icon

## 0.16.0
- Updates wait until the new version opens, and go back to the old one if it doesn't
- Once Prism is code signed, updates must be signed by the same publisher
- Get plugins works on old Java 8 (the Minecraft launcher's), which lacks some newer web certificates
- Plugins can use the game's own classes on every client: `gameClass`, `field` and `method` take each client's name
- Prism's hooks no longer leave entries in Java's system properties, which some crash reporters can't read

## 0.15.0
- Safer and steadier after an outside code review
- Updates retry if the file is busy, and go back to the old version if the new one won't start
- A plugin update must come from the same GitHub repo it was first installed from
- Plugin names, versions and descriptions have length limits
- The app has an icon and version details, and loads Windows DLLs only from System32
- Closing the game saves settings and stops plugins without hanging
- Long plugin lists in the menu sidebar scroll
- Two games share the Prism folder safely (logs, cache and settings)

## 0.14.1
- Two games running Prism at once (say Lunar and vanilla) no longer stop each other's plugins from loading

## 0.14.0
- Works on **vanilla** and **Forge** 1.8.9 too, not just Lunar: hooks, chat, commands, the menu and plugins
- Auto-inject picks up any 1.8.9 game (Lunar, Forge or vanilla)
- Packet names are the same on every client (`S02PacketChat` on vanilla too)
- A plugin built for a newer Java than the game runs says so in chat

## 0.13.1
- Smoother rounded corners and borders in the menu, especially at large GUI scales

## 0.13.0
- New **Layout** setting (Prism page): the classic window, or a **drawer** on the right that keeps the game in view
- In the drawer, click a plugin to open its settings right under it; Get plugins is at the bottom
- Text with dashes, curly quotes or "…" shows properly in the menu

## 0.12.1
- In game: **Get plugins** in the menu installs and updates plugins from the website
- `/prism browse` opens it; `/prism install <plugin>` installs or updates one from chat
- The app checks for updates every hour and when you come back to it; click the version to check now
- Browse in the app always shows the latest list

## 0.12.0
- Plugin manager in the app: Plugins → **Browse** lists the plugins approved on the website; install, update or remove them in one click
- Installed plugins show "Update to …" when the website has a newer version
- Every download must match the exact jar approved on the website
- Example plugin 1.2.0: `/example` also says its version

## 0.11.1
- Finds the game's class loader the exact way first (from the loaded Minecraft class), and logs how
- The app logs the games it sees and what it injects to `logs\app.log`
- Example plugin: no longer logs your key presses; J hides or shows its label

## 0.11.0
- The app updates itself: it checks for new versions and installs one with one click
- After an update, the app shows what's new
- A game still running an older Prism shows "Reload" to switch it to the new version
- New "Check for updates" setting in the app (on by default)
- Plugin API: `TickEvent` is now a new event each tick (`TickEvent.INSTANCE` is gone)

## 0.10.1
- `Player.npc()`: Hypixel's NPCs and bots no longer count as players, even while they're in the tab list

## 0.10.0
- Fixes from the first outside review, including an unload crash and plugin freezes
- Plugins only see the `prism.api` packages
- Plugin `onEnable`/`onDisable` never run on the game's thread

## 0.9.0
- Game data: inventory, all entities, block lookups, real vs fake players

## 0.8.0
- Game data: you, other players, tab list, sidebar

## 0.7.0
- Menu themes: Frost, Classic, Neon, Midnight, Cozy, Mono

## 0.6.1
- Menu key is read from the keyboard; the default is Right Ctrl (Lunar uses Right Shift)

## 0.6.0
- In-game menu (Right Ctrl or `/prism`)

## 0.5.0
- Plugin settings, in the app and in game
- Turn plugins on and off

## 0.4.0
- Chat events and slash commands

## 0.3.1
- Server list pings no longer count as joins

## 0.3.0
- Packets: read, send, cancel; connect and disconnect events

## 0.2.0
- Game hooks: ticks, HUD and world drawing, keys, mouse

## 0.1.0
- Injector, desktop app, auto-inject, hot-reloading plugins
