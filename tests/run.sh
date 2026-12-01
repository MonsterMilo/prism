#!/usr/bin/env bash
# End-to-end test on Linux: a stand-in game (MCP names, own class loader, client thread) gets the
# agent loaded with jcmd, then we check load, chat, hot reload, removal and unload.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
GAME=""; W="$(mktemp -d)"; trap 'kill $GAME 2>/dev/null || true; rm -rf "$W"' EXIT
fail() { echo "FAIL: $1"; echo "--- game output"; cat "$W/out.txt"; echo "--- prism.log"; cat "$W/home/logs/prism.log" 2>/dev/null; exit 1; }
say() { printf '%s\n' "$@" > "$W/net/say.tmp"; mv "$W/net/say.tmp" "$W/net/say"; for _ in $(seq 1 50); do [ -e "$W/net/say" ] || return 0; sleep 0.1; done; fail "chat lines not typed"; }
wait_for() { for _ in $(seq 1 100); do grep -q "$2" "$1" 2>/dev/null && return 0; sleep 0.1; done; fail "timed out waiting for '$2' in $(basename "$1")"; }

(cd "$ROOT/java" && gradle -q build)
(cd "$ROOT" && cargo build -q -p prism-agent)
mkdir -p "$W/classes/game" "$W/classes/launcher" "$W/home/bin" "$W/home/plugins"
SRC="$ROOT/tests/fake-game/src"
NETTY="$W/netty.jar"
# Gradle already downloaded it for the core (compileOnly); fall back to Maven Central
CACHED=$(find "$HOME/.gradle/caches/modules-2" -name 'netty-all-4.0.23.Final.jar' 2>/dev/null | head -1)
if [ -n "$CACHED" ]; then cp "$CACHED" "$NETTY"
else curl -sSfL --retry 4 --retry-all-errors -o "$NETTY" https://repo1.maven.org/maven2/io/netty/netty-all/4.0.23.Final/netty-all-4.0.23.Final.jar; fi
javac -d "$W/classes/game" -cp "$NETTY" $(find "$SRC/net" -name '*.java')
(cd "$W/classes/game" && jar cf "$W/game.jar" .)
javac -d "$W/classes/launcher" "$SRC/launcher/Launcher.java"
cp "$ROOT/java/core/build/libs/prism-core.jar" "$W/home/bin/prism-core.jar"
cp "$ROOT/java/example-plugin/build/libs/example-plugin.jar" "$W/home/plugins/example.jar"
mkdir -p "$W/hooktest"
javac -d "$W/hooktest" -cp "$ROOT/java/api/build/libs/prism-api.jar" "$ROOT/tests/hook-plugin/src/hooktest/HookTestPlugin.java"
cp "$ROOT/tests/hook-plugin/plugin.properties" "$W/hooktest/"
(cd "$W/hooktest" && jar cf "$W/home/plugins/hooktest.jar" .)

mkdir -p "$W/net"; java -Dfake.net="$W/net" -Dfake.keys="$W/keys" -Dstdout.encoding=UTF-8 -Dfile.encoding=UTF-8 -XX:+EnableDynamicAgentLoading -cp "$W/classes/launcher" launcher.Launcher "$W/game.jar" "$NETTY" > "$W/out.txt" 2>&1 &
GAME=$!
sleep 0.5   # inject while the game is still "loading"
jcmd $GAME JVMTI.agent_load "$ROOT/target/debug/libprism_agent.so" "$W/home|$W/home/bin/prism-core.jar" >/dev/null

wait_for "$W/out.txt" "GAME: started"
wait_for "$W/out.txt" "CHAT\[Client thread\]: §d\[Prism\] §fLoaded Example, HookTest"
wait_for "$W/out.txt" "CHAT\[Client thread\]: §d\[Example\] §fHello!"
grep -q "mcp names" "$W/home/logs/prism.log" || fail "mappings not detected as mcp"
echo "ok  injected, core started on the game's class loader, plugin loaded, chat on client thread"

# hooks
grep -q "hooks placed: 8" "$W/home/logs/prism.log" || fail "not all 8 hooks placed"
wait_for "$W/home/logs/prism.log" "counts tick=[1-9][0-9]* overlay=[1-9][0-9]* world=[1-9]"
grep -q "overlay size 427x240 pt 0.5" "$W/home/logs/prism.log" || fail "overlay event values wrong"
wait_for "$W/out.txt" "DRAW text '§dPrism"
echo "ok  tick, HUD and world events fire; drawing works"
touch "$W/keys"
wait_for "$W/out.txt" "GAME KEY -100 true"
grep -q "GAME KEY 31 true" "$W/out.txt" || fail "key 31 should reach the game"
grep -q "GAME KEY 30 " "$W/out.txt" && fail "key 30 should have been cancelled"
grep -q "key event 30 true" "$W/home/logs/prism.log" || fail "no key event"
grep -q "mouse event 0 true" "$W/home/logs/prism.log" || fail "no mouse event"
echo "ok  key and mouse events, cancel works"

# packets
touch "$W/net/ping"
wait_for "$W/out.txt" "GAME pinged"
sleep 0.3
grep -q "connect event" "$W/home/logs/prism.log" && fail "a server list ping counted as a connection"
grep -q "S02PacketChat ping" "$W/home/logs/prism.log" && fail "a ping's packets raised events"
grep -q "disconnect event" "$W/home/logs/prism.log" && fail "a ping's close raised a disconnect event"
echo "ok  server list pings are not connections"
touch "$W/net/connect"
wait_for "$W/home/logs/prism.log" "connect event embedded"
wait_for "$W/out.txt" "SERVER GOT C01PacketChatMessage hello from plugin"
wait_for "$W/out.txt" "GAME RECV CLIENTBOUND S02PacketChat injected"
echo "ok  connect event; plugin sends to the server and to the game"
touch "$W/net/traffic"
wait_for "$W/out.txt" "SERVER GOT C01PacketChatMessage /hub"
wait_for "$W/out.txt" "GAME RECV CLIENTBOUND S02PacketChat replaced"
wait_for "$W/out.txt" "GAME RECV SERVERBOUND S02PacketChat server side"
grep -q "S02PacketChat secret" "$W/out.txt" && fail "cancelled packet reached the game"
grep -q "/blocked" "$W/out.txt" && fail "cancelled packet reached the server"
grep -q "recv S02PacketChat server side" "$W/home/logs/prism.log" && fail "server-side connection was hooked"
grep -q "recv S02PacketChat hello" "$W/home/logs/prism.log" || fail "no receive event"
grep -q "send C01PacketChatMessage /hub" "$W/home/logs/prism.log" || fail "no send event"
grep -q "S02PacketChat injected" "$W/home/logs/prism.log" && fail "receive() should not raise an event"
echo "ok  receive/send events, cancel, replace; server side left alone"
# chat and commands
touch "$W/net/chat"
wait_for "$W/out.txt" "GAME CHAT 2 §6action"
sleep 0.2
L="$W/home/logs/prism.log"; O="$W/out.txt"
grep -q "SERVER GOT C01PacketChatMessage hi$" "$O" || fail "plain chat didn't reach the server"
grep -q "SERVER GOT C01PacketChatMessage censored" "$O" || fail "ChatSendEvent.setMessage didn't change the message"
grep -q "SERVER GOT C01PacketChatMessage censor me" "$O" && fail "the original message was sent too"
grep -q "§d\[HookTest\] §fHello big|world (as hello)" "$O" || fail "/hello didn't run"
grep -q "§d\[HookTest\] §fHello two words|x (as hooktest:hello)" "$O" || fail "/plugin:name or quoted args don't work"
grep -q "§d\[HookTest\] §fHello alias (as hey)" "$O" || fail "alias didn't run"
grep -q "§d\[HookTest\] §cThat command failed" "$O" || fail "a throwing command wasn't reported"
grep -q "boom" "$L" || fail "a throwing command wasn't logged"
grep -q "§d\[HookTest\] §cUsage: /hello <words...>" "$O" || fail "no usage line"
grep -q "§d/hello §8<words...> §7- Says hello §8(HookTest)" "$O" || fail "/prism help doesn't list plugin commands"
grep -q "SERVER GOT C01PacketChatMessage /server-cmd arg" "$O" || fail "an unknown /command didn't reach the server"
grep -q "SERVER GOT C01PacketChatMessage /hello big" "$O" && fail "a Prism command reached the server"
grep -q "SERVER GOT C01PacketChatMessage /hello raw" "$O" || fail "Game.sendChat didn't send"
grep -q "chat send /hello raw" "$L" && fail "Game.sendChat raised ChatSendEvent"
grep -q "chat send /hello" "$L" && fail "a Prism command raised ChatSendEvent"
grep -q "GAME CHAT 1 §eserver says hi" "$O" || fail "system message not shown"
[ "$(grep -c 'chat recv SYSTEM server says hi | §eserver says hi on Client thread' "$L")" = 1 ] || fail "chat event not raised exactly once on the client thread"
grep -q "chat recv .* on Netty" "$L" && fail "chat event raised on the network thread"
grep -q "buy spam" "$O" && fail "cancelled chat was shown"
grep -q "GAME CHAT 0 §breplaced" "$O" || fail "replaced chat not shown"
grep -q "chat recv ACTION_BAR action" "$L" || fail "no action bar event"
echo "ok  chat events (receive/send, cancel, replace), commands, aliases, usage, errors, sendChat"

# settings
C="$W/home/config"
wait_for "$C/hooktest.schema.json" '"key": "general.speed"'
grep -q '"min": 0.5' "$C/hooktest.schema.json" || fail "schema has no slider range"
grep -q '"labels": \["Fast", "Slow"\]' "$C/hooktest.schema.json" || fail "schema has no choice labels"
grep -q '"default": "#FFB37DFF"' "$C/hooktest.schema.json" || fail "schema colour default wrong"
grep -q "settings at enable speed=1.0 mode=Fast count=3 flag=true name=steve bind=54 color=ffb37dff" "$L" || fail "defaults wrong"
say "/prism set hooktest general.speed 3.6" "/prism set hooktest general.mode slow" "/prism set hooktest general.count 99" "/prism set hooktest general.flag maybe"
wait_for "$L" "setting general.count = 10"
grep -q "setting general.speed = 3.5" "$L" || fail "slider not stepped (3.6 -> 3.5)"
grep -q "setting general.mode = Slow" "$L" || fail "choice not set by name"
grep -q "§d\[Prism\] §fSpeed = 3.5" "$O" || fail "/prism set didn't answer"
grep -q "§d\[Prism\] §cFlag: use on or off" "$O" || fail "bad value not rejected"
wait_for "$C/hooktest.json" '"general.count": 10'
grep -q '"general.mode": "SLOW"' "$C/hooktest.json" || fail "choice not saved by name"
# the desktop app edits the file
sed -i 's/"general.speed": 3.5/"general.speed": 2.0, "general.name": "alex"/' "$C/hooktest.json"
wait_for "$L" "setting general.name = alex"
wait_for "$L" "setting general.speed = 2.0"
touch "$C/actions/hooktest@general.ping"
wait_for "$L" "button pressed on Client thread"
say "/prism settings hooktest"
wait_for "$O" "§d\[Prism\] §f§dgeneral.speed §7Speed = §f2.0"
say "/prism off hooktest"
wait_for "$O" "§d\[Prism\] §fDisabled HookTest"
grep -q '"disabled": \["hooktest"\]' "$C/prism.json" || fail "off not saved"
echo '{"disabled": []}' > "$C/prism.json"   # the desktop app turns it back on
wait_for "$O" "§d\[Prism\] §fEnabled HookTest"
wait_for "$L" "settings at enable speed=2.0 mode=Slow count=10 flag=true name=alex"
say "/prism plugins"
wait_for "$O" "Plugins (2): §aExample"
echo "ok  settings: schema, /prism set, clamping, saving, app edits and buttons, plugins on/off, values kept"

touch "$W/net/close"
wait_for "$W/home/logs/prism.log" "disconnect event"
echo "ok  disconnect event"
touch "$W/net/connect"   # leave a connection open for the re-inject check at the end
wait_for "$W/out.txt" "GAME connected"

# hot reload: replace the jar with a new version (different properties -> different file)
mkdir -p "$W/p2"; (cd "$W/p2" && unzip -q "$W/home/plugins/example.jar" && sed -i 's/version=1.0.0/version=1.0.1/' plugin.properties && jar cf "$W/example2.jar" .)
cp "$W/example2.jar" "$W/home/plugins/example.jar"
wait_for "$W/home/logs/prism.log" "enabled Example 1.0.1"
wait_for "$W/out.txt" "§fReloaded Example"
grep -q "disabled Example 1.0.0" "$W/home/logs/prism.log" || fail "old version not disabled"
grep -q "is already" "$W/home/logs/prism.log" && fail "a reloaded plugin's old commands were left registered"
echo "ok  hot reload"

# a broken plugin must not break the others
echo "not a jar" > "$W/home/plugins/broken.jar"
wait_for "$W/out.txt" "broken.jar failed to load"
echo "ok  broken plugin reported"
rm "$W/home/plugins/broken.jar"

rm "$W/home/plugins/example.jar" "$W/home/plugins/hooktest.jar"
wait_for "$W/home/logs/prism.log" "disabled Example 1.0.1"
echo "ok  plugin removed"

touch "$W/home/bin/unload-$GAME"
wait_for "$W/home/logs/agent.log" "unloaded"
grep -q "stopped" "$W/home/logs/prism.log" 2>/dev/null || grep -q "stopped" "$W/home/logs/prism.old.log" || fail "core not stopped"
kill -0 $GAME || fail "game died after unload"
grep -q "hooks removed" "$W/home/logs/prism.log" "$W/home/logs/prism.old.log" 2>/dev/null || fail "hooks not removed"
touch "$W/keys"
wait_for "$W/out.txt" "GAME KEY 30 true"
touch "$W/net/traffic"
wait_for "$W/out.txt" "GAME RECV CLIENTBOUND S02PacketChat secret"
touch "$W/net/chat"
wait_for "$W/out.txt" "SERVER GOT C01PacketChatMessage /hello big world"
wait_for "$W/out.txt" "GAME CHAT 0 buy spam now"
echo "ok  unloaded, hooks and packet handler removed (game back to normal), game still running"

# inject again after unload (the app's Inject button after Unload)
cp "$ROOT/java/example-plugin/build/libs/example-plugin.jar" "$W/home/plugins/example.jar"
(cd "$W/hooktest" && jar cf "$W/home/plugins/hooktest.jar" .)
: > "$W/out.txt.mark"; LINES=$(wc -l < "$W/out.txt")
jcmd $GAME JVMTI.agent_load "$ROOT/target/debug/libprism_agent.so" "$W/home|$W/home/bin/prism-core.jar" >/dev/null
for _ in $(seq 1 100); do tail -n +$((LINES+1)) "$W/out.txt" | grep -q "Loaded Example" && break; sleep 0.1; done
tail -n +$((LINES+1)) "$W/out.txt" | grep -q "Loaded Example" || fail "re-inject didn't load"
for _ in $(seq 1 50); do grep -q "hooks placed: 8" "$W/home/logs/prism.log" && break; sleep 0.1; done
grep -q "hooks placed: 8" "$W/home/logs/prism.log" || fail "hooks not placed after re-inject"
wait_for "$W/home/logs/prism.log" "enabled, connected=true server=embedded"   # attached to the open connection
echo "ok  injected again, hooks placed again"
echo "ALL PASSED"
