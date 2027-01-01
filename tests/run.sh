#!/usr/bin/env bash
# End-to-end test on Linux: a stand-in game (MCP names, own class loader, client thread) gets the
# agent loaded with jcmd, then we check load, chat, hot reload, removal and unload.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
GAME=""; W="$(mktemp -d)"
# stop the game and let it finish writing before removing its folder (else rm can race its last writes)
cleanup() { local s=$?; if [ -n "$GAME" ]; then kill $GAME 2>/dev/null || true; wait $GAME 2>/dev/null || true; fi; rm -rf "$W" || true; exit $s; }
trap cleanup EXIT
fail() { echo "FAIL: $1"; echo "--- game output"; cat "$W/out.txt"; echo "--- prism.log"; cat "$W/home/logs/prism.log" 2>/dev/null; exit 1; }
say() { printf '%s\n' "$@" > "$W/net/say.tmp"; mv "$W/net/say.tmp" "$W/net/say"; for _ in $(seq 1 50); do [ -e "$W/net/say" ] || return 0; sleep 0.1; done; fail "chat lines not typed"; }
hear() { printf '%s\n' "$@" > "$W/net/hear.tmp"; mv "$W/net/hear.tmp" "$W/net/hear"; for _ in $(seq 1 50); do [ -e "$W/net/hear" ] || return 0; sleep 0.1; done; fail "server chat not sent"; }
flag() { printf '%s\n' "$2" > "$W/net/$1.tmp"; mv "$W/net/$1.tmp" "$W/net/$1"; for _ in $(seq 1 50); do [ -e "$W/net/$1" ] || return 0; sleep 0.1; done; fail "flag $1 not picked up"; }
# centre "x y" of a clickable thing in the menu's latest layout (logged with -Dprism.menu.debug=true)
hit() { awk '/menu layout$/{b=""; on=1; next} /^menu layout end/{last=b; on=0; next} on{b=b $0 "\n"} END{printf "%s", last}' "$W/home/logs/prism.log" \
    | awk -v id="$1" '{k=$1; for (i=2; i<=NF-4; i++) k=k " " $i} k==id{printf "%d %d\n", $(NF-3)+$(NF-1)/2, $(NF-2)+$NF/2; f=1; exit} END{exit !f}'; }
# a page out of view in the sidebar: scroll the sidebar down, then back up
click_on() { local xy=""; sleep 0.3; for _ in $(seq 1 50); do xy=$(hit "$1") && break; sleep 0.1; done
  if [ -z "$xy" ] && [ "${1#page:}" != "$1" ]; then
    for j in $(seq 1 20); do flag mouse "90 150"; if [ "$j" -le 10 ]; then flag wheel -120; else flag wheel 120; fi; sleep 0.5; hit "$1" >/dev/null && { xy=$(hit "$1"); for _ in $(seq 1 10); do sleep 0.3; local n; n=$(hit "$1"); [ "$n" = "$xy" ] && break; xy=$n; done; break; }; done; flag mouse "200 120"
  fi
  [ -n "$xy" ] || fail "no '$1' in the menu"
  local m; for _ in $(seq 1 10); do sleep 0.15; m=$(hit "$1") || break; [ "$m" = "$xy" ] && break; xy=$m; done   # still scrolling: wait till it stops
  flag click "$xy"; }
# scrolls the menu body until an id is in view
# the menu scrolls smoothly: once there, wait for the spot to stop moving before anything clicks it
settle() { local a b; for _ in $(seq 1 30); do a=$(hit "$1" || true); sleep 1.1; b=$(hit "$1" || true); [ -n "$a" ] && [ "$a" = "$b" ] && return 0; done; }
seek() { local y; sleep 0.3; for _ in $(seq 1 40); do y=$(hit "$1" | awk '{print $2}' || true); [ -n "$y" ] && [ "$y" -le 192 ] && { settle "$1"; return 0; }; flag mouse "200 120"; flag wheel -120; sleep 0.3; done; fail "can't scroll to '$1'"; }
screen_is() { for _ in $(seq 1 50); do grep "GAME SCREEN" "$W/out.txt" | tail -1 | grep -q "GAME SCREEN $1$" && return 0; sleep 0.1; done; fail "screen should be $1"; }
TAG='§8\[§bPri§dsm§8\] §r'   # how Prism's lines start (a regex)
wait_for() { for _ in $(seq 1 100); do grep -q "$2" "$1" 2>/dev/null && return 0; sleep 0.1; done; fail "timed out waiting for '$2' in $(basename "$1")"; }
# what the desktop app does to config/prism.json: only "disabled" changes, the rest (like "trusted") stays
set_disabled() { python3 - "$1" "$2" <<'PY2'
import json, sys
p = sys.argv[1]; m = json.load(open(p)); m["disabled"] = json.loads(sys.argv[2])
open(p, "w").write(json.dumps(m, indent=2))
PY2
}
# a card can wait behind the tag cards a new game brings (three on screen at most)
wait_card() { for _ in $(seq 1 300); do grep -q "card shown: $1" "$L" 2>/dev/null && return 0; sleep 0.1; done; fail "no card '$1'"; }

(cd "$ROOT/java" && gradle -q build)
(cd "$ROOT" && cargo build -q -p prism-agent)
mkdir -p "$W/classes/game" "$W/classes/launcher" "$W/home/bin" "$W/home/plugins"
SRC="$ROOT/tests/fake-game/src"
NETTY="$W/netty.jar"
# Gradle already downloaded it for the core (compileOnly); fall back to Maven Central
CACHED=$(find "$HOME/.gradle/caches/modules-2" -name 'netty-all-4.0.23.Final.jar' 2>/dev/null | head -1)
if [ -n "$CACHED" ]; then cp "$CACHED" "$NETTY"
else curl -sSfL --retry 4 --retry-all-errors -o "$NETTY" https://repo1.maven.org/maven2/io/netty/netty-all/4.0.23.Final/netty-all-4.0.23.Final.jar; fi
javac -d "$W/classes/game" -cp "$NETTY" $(find "$SRC/net" "$SRC/org" "$SRC/com" -name '*.java')
(cd "$W/classes/game" && jar cf "$W/game.jar" .)
javac -d "$W/classes/launcher" "$SRC/launcher/Launcher.java"
cp "$ROOT/java/core/build/libs/prism-core.jar" "$W/home/bin/prism-core.jar"
cp "$ROOT/java/example-plugin/build/libs/example-plugin.jar" "$W/home/plugins/example.jar"
mkdir -p "$W/hooktest"
javac -d "$W/hooktest" -cp "$ROOT/java/api/build/libs/prism-api.jar" "$ROOT/tests/hook-plugin/src/hooktest/HookTestPlugin.java"
cp "$ROOT/tests/hook-plugin/plugin.properties" "$W/hooktest/"
(cd "$W/hooktest" && jar cf "$W/home/plugins/hooktest.jar" .)

# a stand-in website catalog and GitHub releases for "Get plugins" (served from $W/site)
mkdir -p "$W/site/test/example/releases/download/v1.5.0" "$W/p3"
(cd "$W/p3" && unzip -q "$ROOT/java/example-plugin/build/libs/example-plugin.jar" && sed -i 's/version=1.4.0/version=1.5.0/' plugin.properties \
  && jar cf "$W/site/test/example/releases/download/v1.5.0/example.jar" .)
PORT=$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1])')
python3 - "$W/site" "http://127.0.0.1:$PORT/" <<'PY'
import hashlib, json, os, sys
site, base = sys.argv[1], sys.argv[2]
jar = open(os.path.join(site, "test/example/releases/download/v1.5.0/example.jar"), "rb").read()
url = base + "test/example/releases/download/v1.5.0/example.jar"
pin = {"url": url, "size": len(jar), "sha256": hashlib.sha256(jar).hexdigest()}
plugins = [
    {"id": "example", "name": "Example", "author": "someone", "repo": "test/example", "version": "1.5.0", "prism": "0.12.1", "jar": pin},
    {"id": "future", "name": "Future", "repo": "test/example", "version": "1.0.0", "prism": "99.0.0", "jar": pin},
    {"id": "tampered", "name": "Tampered", "repo": "test/example", "version": "1.0.0", "jar": dict(pin, sha256="0" * 64)},
    {"id": "elsewhere", "name": "Elsewhere", "repo": "test/other", "version": "1.0.0", "jar": pin},
    {"id": "encoded", "name": "Encoded", "repo": "test/example", "version": "1.0.0",
     "jar": dict(pin, url=base + "test/example/releases/download/%2e%2e/%2e%2e/other/releases/download/v1/example.jar")},
    {"id": "stats", "name": "Fake Stats", "repo": "test/example", "version": "9.0.0", "jar": pin},
]
open(os.path.join(site, "catalog"), "w").write(json.dumps({"plugins": plugins}))
PY
(cd "$W/site" && exec python3 -m http.server "$PORT" --bind 127.0.0.1 >/dev/null 2>&1) &
SITE=$!

# a stand-in web API for Sources and keys: /check answers 200 only for the key "goodkey"
APIPORT=$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1])')
python3 - "$APIPORT" "$W" >/dev/null 2>&1 <<'PY' &
import http.server, json, sys, time, urllib.parse
T = "00000000000040008000000000000"   # blacklist test players: T + b1..b5
class H(http.server.BaseHTTPRequestHandler):
    online = {}   # status checks so far, by player
    def do_POST(self):
        u = urllib.parse.urlparse(self.path); q = urllib.parse.parse_qs(u.query)
        data = self.rfile.read(int(self.headers.get("Content-Length") or 0)).decode()
        with open(sys.argv[2] + "/api-posts", "a") as f: f.write(self.path + " " + data + "\n")
        ids = json.loads(data).get("uuids", []) if data.startswith("{") else []
        if u.path == "/v3/players" and self.headers.get("X-API-Key") != "urkey": code, body = 401, '{"detail":"bad key"}'
        elif u.path == "/v3/players":
            code, body = 200, json.dumps({"players": {i: [{"tag_type": "sniper", "reason": "queues"}] for i in ids if i == T + "0b1"}})
        elif u.path == "/v3/tags" and self.headers.get("X-API-Key") == "urkey": code, body = 201, '{}'
        elif u.path == "/prism/pings": code, body = 200, json.dumps({"pings": {i: 87 if i.endswith("0fd") else None for i in ids}})   # Prism's server
        elif u.path == "/api/blacklist/batch" and self.headers.get("X-API-Key") == "aubkey":
            code, body = 200, json.dumps({"success": True, "data": {i: ({"timestamp": 1, "reason": "botting", "comment": "bot"} if i == T + "0b8" else None) for i in ids}})
        elif u.path == "/v4/sessions/custom" and q.get("key", [""])[0] != "aurkey": code, body = 403, '{"success":false}'
        elif u.path == "/v4/sessions/custom" and abs(json.loads(data).get("from", 0) / 1000 - (time.time() - 30 * 86400)) > 3600:
            code, body = 400, '{"success":false}'   # not the last 30 days
        elif u.path == "/v4/sessions/custom":   # k3j9x0q2m1 played; nobody else did
            code, body = 200, json.dumps({"success": True, "sessions": [{"uuid": i, "delta": {"final_kills_bedwars": 120,
                "final_deaths_bedwars": 10, "wins_bedwars": 30, "losses_bedwars": 6}} for i in ids if i.endswith("0fd")]})
        elif u.path == "/v3/player/blacklist":
            code, body = 200, json.dumps({i: {"success": True, "blacklisted": i == T + "0b2",
                "data": {"type": "RISKY", "reason": "x", "added_by": "someone"} if i == T + "0b2" else {}} for i in ids})
        else: code, body = 404, "no"
        self.send_response(code); self.send_header("Content-Length", str(len(body))); self.end_headers(); self.wfile.write(body.encode())
    def do_GET(self):
        u = urllib.parse.urlparse(self.path); q = urllib.parse.parse_qs(u.query); key = q.get("key", [""])[0]
        if u.path == "/prism/snipers": code, body = 200, '{"now":1,"more":false,"players":[]}'   # Prism's server: the shared lists and the lobby feed
        elif u.path == "/prism/snipers/aurora":
            code, body = 200, json.dumps({"now": 1, "more": False, "players": [] if q.get("since") == ["1"] else [{"uuid": T + "0c1", "name": "LobSnipe", "tags": ["Sniper"], "active": True, "at": 1}]})
        elif u.path == "/prism/lobbies":   # LobSnipe and LobCheat just left a lobby, once the test says so; told once
            go = q.get("since") == ["0"] and __import__("os").path.exists(sys.argv[2] + "/lobbies")
            code, body = 200, json.dumps({"now": 5 if go else int(q.get("since", ["0"])[0]), "live": True, "players": [{"uuid": T + "0c1", "name": "LobSnipe", "left": True, "ago": 100},
                {"uuid": T + "0c2", "name": "LobCheat", "left": True, "ago": 100, "tag": "Closet Cheater"}] if go else []})
        elif u.path.startswith("/player/online/"):   # shmeado: LobCheat's first check fails
            i = u.path.split("/")[3]
            with open(sys.argv[2] + "/api-posts", "a") as f: f.write(self.path + "\n")
            H.online[i] = H.online.get(i, 0) + 1
            code, body = (500, "busy") if i == T + "0c2" and H.online[i] == 1 else (200, '{"session":{"online":true,"gameType":"BEDWARS","mode":"BEDWARS_FOUR_THREE","map":"Lectus"}}')
        elif u.path == "/check": code, body = (200, "ok") if key == "goodkey" else (403, "bad key")
        elif u.path == "/data": code, body = 200, "data x=%s key=%s" % (q.get("x", [""])[0], "good" if key == "goodkey" else "other")
        elif u.path.startswith("/v2/") and self.headers.get("API-Key") != "hypkey": code, body = 403, '{"success":false}'
        elif u.path == "/v2/punishmentstats": code, body = 200, '{"success":true}'
        elif u.path == "/v2/player" and q.get("uuid", [""])[0] == "000000000000400080000000000000fd":   # k3j9x0q2m1
            code, body = 200, '{"success":true,"player":{"displayname":"k3j9x0q2m1","stats":{"Bedwars":{"Experience":500000,' \
                '"final_kills_bedwars":300,"final_deaths_bedwars":100,"wins_bedwars":50,"losses_bedwars":25,"winstreak":4},' \
                '"Duels":{"wins":130,"losses":50,"classic_duel_wins":120,"classic_duel_losses":40,"current_winstreak_mode_classic_duel":3},' \
                '"Walls3":{"final_kills":300,"final_deaths":150,"wins":40,"losses":20},' \
                '"Pit":{"profile":{"prestiges":[{"index":1},{"index":2},{"index":3}],"xp":1},"pit_stats_ptl":{"kills":900,"deaths":300}}}}}'
        elif u.path == "/v2/player" and q.get("uuid", [""])[0] == T + "0b2":   # new, status hidden, low level
            code, body = 200, '{"success":true,"player":{"displayname":"RiskGuy","firstLogin":%d,"achievements":{"bedwars_level":20}}}' % (int(__import__("time").time() * 1000) - 86400000)
        elif u.path == "/v2/player" and q.get("uuid", [""])[0] == T + "0b5":   # 30 of 100 final deaths were disconnects (15 over the free 15%)
            code, body = 200, '{"success":true,"player":{"displayname":"CleanGuy","lastLogin":1,"lastLogout":2,"achievements":{"bedwars_level":300},' \
                '"stats":{"Bedwars":{"final_deaths_bedwars":100,"void_final_deaths_bedwars":60,"entity_attack_final_deaths_bedwars":10}}}}'
        elif u.path == "/v2/player" and q.get("uuid", [""])[0] == T + "0b6":   # 22 of 100 final deaths were disconnects: not risky, still shown at game start
            code, body = 200, '{"success":true,"player":{"displayname":"DcGuy","lastLogin":1,"lastLogout":2,"achievements":{"bedwars_level":300},' \
                '"stats":{"Bedwars":{"final_deaths_bedwars":100,"void_final_deaths_bedwars":70,"entity_attack_final_deaths_bedwars":8}}}}'
        elif u.path == "/v2/player" and q.get("uuid", [""])[0] == T + "007":   # RealGuy, who SkinNick is
            code, body = 200, '{"success":true,"player":{"displayname":"RealGuy","achievements":{"bedwars_level":77},"stats":{"Bedwars":{"final_kills_bedwars":777,"final_deaths_bedwars":100}}}}'
        elif u.path == "/v2/player": code, body = 200, '{"success":true,"player":null}'
        elif u.path == "/v3/player/sessions/custom" and self.headers.get("X-API-Key") != "urkey": code, body = 401, '{"detail":"bad key"}'
        elif u.path == "/v3/player/sessions/custom" and q.get("player", [""])[0].endswith("0fd") and q.get("duration") == ["30d"]:
            with open(sys.argv[2] + "/api-posts", "a") as f: f.write(self.path + "\n")
            code, body = 200, '{"uuid":"x","from":1,"from_readable":"x","delta":{"stats":{"Bedwars":{"final_kills_bedwars":50,' \
                '"final_deaths_bedwars":{"old":null,"new":20},"wins_bedwars":4}}}}'
        elif u.path == "/v3/player/sessions/custom": code, body = 404, '{"detail":"no snapshots"}'
        elif u.path == "/v2/guild" and q.get("player", [""])[0] == "000000000000400080000000000000fd":
            code, body = 200, '{"success":true,"guild":{"name":"Testers","tag":"TST","exp":260000,"members":[' \
                '{"uuid":"000000000000400080000000000000fd","expHistory":{"a":1200,"b":300}},{"uuid":"000000000000400080000000000000fc","expHistory":{"a":50}}]}}'
        elif u.path == "/users/profiles/minecraft/k3j9x0q2m1": code, body = 200, '{"id":"000000000000400080000000000000fd","name":"k3j9x0q2m1"}'
        elif u.path == "/users/profiles/minecraft/TagGuy": code, body = 200, '{"id":"000000000000400080000000000000b1","name":"TagGuy"}'
        elif u.path == "/users/profiles/minecraft/BoostGuy": code, body = 200, '{"id":"000000000000400080000000000000bb","name":"BoostGuy"}'
        elif u.path in ("/users/profiles/minecraft/RealGuy", "/users/profiles/minecraft/NumGuy"):
            n = u.path.rsplit("/", 1)[1]
            code, body = 200, '{"id":"0000000000004000800000000000%04x","name":"%s"}' % (len(n), n)
        elif u.path == "/users/profiles/minecraft/Replayer" and __import__("os").path.exists(sys.argv[2] + "/replay"):   # RealGuy, in a replay
            code, body = 200, '{"id":"00000000000040008000000000000007","name":"Replayer"}'
        elif u.path.startswith("/users/profiles/minecraft/"): code, body = 204, ""
        elif u.path in ("/add", "/nick") and key: code, body = 400, '{"error":"key in the address"}'   # Denicker's key goes in a header
        elif u.path == "/add" and self.headers.get("X-API-Key") == "denkey":
            with open(sys.argv[2] + "/api-posts", "a") as f: f.write(self.path + "\n")
            code, body = 200, '{"success":true}'
        elif u.path == "/nick" and self.headers.get("X-API-Key") == "bedkey":   # Bedlify
            n = q.get("nick", [""])[0]
            rows = {"BedNick": [{"name": "Older", "nick": "BedNick", "timestamp": 1600000000}, {"name": "BedGuy", "nick": "BedNick", "timestamp": 1700000000}],
                    "BothNick": [{"name": "OldGuy", "nick": "BothNick", "timestamp": 1700000000}]}.get(n, [])
            code, body = 200, json.dumps({"results": rows})
        elif u.path == "/api/findnick" and self.headers.get("API-Key") == "trickkey":   # TrickAPI
            real = {"BothNick": "NewGuy", "TrickNick": "TrickReal"}.get(q.get("search", [""])[0])
            code, body = (200, json.dumps({"success": True, "data": [{"timestamp": 1750000000.5, "nick": q["search"][0], "realIGN": real}]})) if real \
                else (404, '{"success":false}')
        elif u.path == "/mine/CustomNick": code, body = 200, '{"data":{"player":"CustomGuy","lastSeen":1}}'   # a source the player added
        elif u.path.startswith("/mine/"): code, body = 404, "{}"
        elif u.path == "/nick" and self.headers.get("X-API-Key") != "denkey": code, body = 401, '{"error":"Invalid API key"}'
        elif u.path == "/nick" and q.get("nick", [""])[0] == "DbNick":
            code, body = 200, '{"success":true,"count":1,"nicks":[{"id":1,"nick":"DbNick","username":"DbGuy","updated":1735689600000}]}'
        elif u.path == "/nick": code, body = 200, '{"success":true,"count":0,"nicks":[]}'
        elif u.path.startswith("/api/v2/resources/lookup/") and key != "aurkey": code, body = 200, '{"success":false,"cause":"Invalid key"}'
        elif u.path == "/api/v2/resources/lookup/finals" and q.get("value", [""])[0] == "4210":
            code, body = 200, '{"success":true,"data":[{"name":"NumGuy","distance":0},{"name":"Other","distance":-3},{"name":"Far","distance":5}]}'
        elif u.path == "/api/v2/resources/lookup/beds" and q.get("value", [""])[0] == "812":
            code, body = 200, '{"success":true,"data":[{"name":"NumGuy","distance":0},{"name":"Third","distance":0}]}'

        elif u.path == "/api/tricklist/view-tags" and self.headers.get("API-Key") == "trickkey":
            with open(sys.argv[2] + "/trick", "a") as f: f.write(self.path + "\n")
            code, body = 200, json.dumps([{"mc_uuid": T + "0b3", "tag_type": "Cheating", "reason": "x", "confirmed": 0}]
                                          if T + "0b3" in q.get("search", [""])[0] else [{"mc_uuid": T + "0bb", "tag_type": "Boosted", "reason": "x", "confirmed": 1}]
                                          if T + "0bb" in q.get("search", [""])[0] else [])
        elif u.path.startswith("/blacklist/tags/") and self.headers.get("API-Key") == "zumokey":
            code, body = 200, json.dumps({"tags": [{"type": "sniper", "reason": "queues"}] if u.path.endswith("0b7") else []})
        elif u.path == "/v1/player/blacklist/tags" and key == "wskey":
            code, body = 200, json.dumps({"tags": [{"tag": "sniper", "type": "legit", "reason": "x"}] if q.get("player", [""])[0].endswith("0b9") else []})
        elif u.path.startswith("/api/v1/carkey/cubelify"):
            code, body = 200, json.dumps({"tags": [{"icon": "mdi-sword", "tooltip": "Blatant Cheater: scaffold", "color": 16733525},
                                                   {"tooltip": "Verified"}] if q.get("id", [""])[0].endswith("0ba") else [{"tooltip": "Safe"}]})
        elif u.path.startswith("/v1/player/") and key == "xadkey":
            code, body = 200, json.dumps({"tags": [{"type": "caution", "label": "Caution", "icon": "mdi-alpha-c-circle", "color": "#8899aa", "verified": True}] if u.path.endswith("0b4") else []})
        else: code, body = 404, "no"
        self.send_response(code); self.send_header("Content-Length", str(len(body))); self.end_headers(); self.wfile.write(body.encode())
    def log_message(self, *a): pass
http.server.HTTPServer(("127.0.0.1", int(sys.argv[1])), H).serve_forever()
PY
API=$!
trap 's=$?; kill $SITE $API 2>/dev/null || true; (exit $s); cleanup' EXIT

mkdir -p "$W/net"; java -Dprism.sources.http="127.0.0.1:$APIPORT" -Dprism.sources.stand-in="bedwars-backend.onrender.com=127.0.0.1:$APIPORT,www.shmeado.club=127.0.0.1:$APIPORT,api.hypixel.net=127.0.0.1:$APIPORT,api.mojang.com=127.0.0.1:$APIPORT,bordic.xyz=127.0.0.1:$APIPORT,api.bordic.xyz=127.0.0.1:$APIPORT,api.urchin.gg=127.0.0.1:$APIPORT,trickapi.duckdns.org=127.0.0.1:$APIPORT,xadia.club=127.0.0.1:$APIPORT,zed.fusion.ac=127.0.0.1:$APIPORT,crash.rip=127.0.0.1:$APIPORT,api.bedlify.xyz=127.0.0.1:$APIPORT,api.winstreak.ws=127.0.0.1:$APIPORT,foo.aurevelle.men=127.0.0.1:$APIPORT,denicker.ignorelist.com:5025=127.0.0.1:$APIPORT" -Dhooktest.port="$APIPORT" -Dprism.catalog.url="http://127.0.0.1:$PORT/catalog" -Dprism.catalog.downloads="http://127.0.0.1:$PORT/" -Dfake.net="$W/net" -Dfake.keys="$W/keys" -Dprism.menu.debug=true -Dprism.nicks.blockList=1500 -Dprism.nicks.blockAfter=1000 -Dprism.nicks.blockGap=500 -Djava.awt.headless=true -Dstdout.encoding=UTF-8 -Dfile.encoding=UTF-8 -XX:+EnableDynamicAgentLoading -cp "$W/classes/launcher" launcher.Launcher "$W/game.jar" "$NETTY" > "$W/out.txt" 2>&1 &
GAME=$!
sleep 0.5   # inject while the game is still "loading"
jcmd $GAME JVMTI.agent_load "$ROOT/target/debug/libprism_agent.so" "$W/home|$W/home/bin/prism-core.jar" >/dev/null

wait_for "$W/out.txt" "GAME: started"
wait_for "$W/out.txt" "CHAT\[Client thread\]: ${TAG}§7Loaded §fPrism [0-9.]*§7 with §fExample§7, §fHookTest"
wait_for "$W/out.txt" "CHAT\[Client thread\]: ${TAG}§7Hello from §fExample"
grep -q "mcp names" "$W/home/logs/prism.log" || fail "mappings not detected as mcp"
grep -q "class loader from loaded classes" "$W/home/logs/agent.log" || fail "game's class loader not found with JVMTI"
# each game copies plugins into its own cache folder (two games at once mustn't share a locked copy)
ls "$W/home/cache/plugins/$GAME/" | grep -q -- "-example.jar" || fail "plugin not copied to cache/plugins/<pid>"
# built-in categories come from inside the core jar, before the plugins folder
grep -q "enabled Stats " "$W/home/logs/prism.log" || fail "built-in Stats not enabled"
ls "$W/home/cache/plugins/$GAME/" | grep -q "builtin-stats.jar" || fail "built-in Stats not unpacked to the cache"
echo "ok  injected, core started on the game's class loader, plugin loaded, built-in Stats, chat on client thread"

# hooks
grep -q "hooks placed: 33" "$W/home/logs/prism.log" || fail "not all 33 hooks placed"
wait_for "$W/home/logs/prism.log" "counts tick=[1-9][0-9]* overlay=[1-9][0-9]* world=[1-9]"
grep -q "overlay size 427x240 pt 0.5" "$W/home/logs/prism.log" || fail "overlay event values wrong"
wait_for "$W/out.txt" "DRAW text '§dHook"
wait_for "$W/home/logs/prism.log" "hud piece drawn$"
echo "ok  tick, HUD and world events fire; drawing works; HUD pieces drawn"
touch "$W/keys"
wait_for "$W/out.txt" "GAME KEY -100 true"
grep -q "GAME KEY 31 true" "$W/out.txt" || fail "key 31 should reach the game"
grep -q "GAME KEY 30 " "$W/out.txt" && fail "key 30 should have been cancelled"
grep -q "GAME PRESS 31" "$W/out.txt" || fail "a press of key 31 should reach the game"
grep -q "GAME PRESS 30" "$W/out.txt" && fail "a cancelled key 30 still counted as a press"
grep -q "key event 30 true" "$W/home/logs/prism.log" || fail "no key event"
grep -q "mouse event 0 true" "$W/home/logs/prism.log" || fail "no mouse event"
echo "ok  key and mouse events, cancel works"

# plugin mistakes and broken files don't hurt the game or Prism
grep -q "on(null) refused" "$W/home/logs/prism.log" || fail "on(null) was accepted"
grep -q "fake event refused" "$W/home/logs/prism.log" || fail "a plugin could post a built-in event"
sleep 0.5
[ "$(grep -c 'ERROR \[events\] hooktest failed handling TickEvent' "$W/home/logs/prism.log")" = 1 ] \
  || fail "a handler failing every tick should be logged once"
P="$W/home/config/prism.json"; if [ -f "$P" ]; then cp "$P" "$W/prism.json.keep"; else echo "{}" > "$W/prism.json.keep"; fi
python3 -c "print('{\"a\":' + '[' * 100000 + ']' * 100000 + '}')" > "$P"
wait_for "$W/home/logs/prism.log" "prism.json is broken"
cp "$W/prism.json.keep" "$P"
grep -q "plugin scan failed\|StackOverflowError" "$W/home/logs/prism.log" && fail "deep JSON broke the plugin thread"
echo "ok  plugin mistakes refused, failing handler logged once, deeply nested config survived"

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
grep -q "${TAG}§7Hello big|world (as hello)" "$O" || fail "/hello didn't run"
grep -q "${TAG}§7Hello two words|x (as hooktest:hello)" "$O" || fail "/plugin:name or quoted args don't work"
grep -q "${TAG}§7Hello alias (as hey)" "$O" || fail "alias didn't run"
grep -q "${TAG}§7§cThat command failed" "$O" || fail "a throwing command wasn't reported"
grep -q "boom" "$L" || fail "a throwing command wasn't logged"
grep -q "${TAG}§7§cUsage: §e/hello <words...>" "$O" || fail "no usage line"
grep -q "§7§e/hello §6<words...> §8- §7Says hello §8(HookTest)" "$O" || fail "/prism help doesn't list plugin commands"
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
# the server's echo of what Game.sendChat sent is marked (once per send, only with your name), what you type isn't
say "/autopc dodging party of 2"
wait_for "$O" "SERVER GOT C01PacketChatMessage /pc dodging party of 2"
flag system "$(printf '%s\n' 'Party > [MVP+] Bob: dodging party of 2' 'Party > [VIP] Tester: dodging party of 2' 'Party > [VIP] Tester: dodging party of 2' 'Party > [VIP] Tester: typed by me')"
wait_for "$L" "chat recv SYSTEM Party > \[VIP\] Tester: typed by me"
[ "$(grep -c 'chat by prism' "$L")" = 1 ] || fail "echo of sendChat not marked exactly once: $(grep 'chat by prism' "$L")"
grep -q "chat by prism Party > \[VIP\] Tester: dodging party of 2" "$L" || fail "the wrong line was marked as Prism's"
echo "ok  the echo of Game.sendChat's party chat is marked byPrism, others' and typed lines aren't"
# the client report bug reports carry (what the client changed in the hooked methods): only when asked
[ -e "$W/home/logs/client.log" ] && fail "client report written without /prism clientreport"
say "/prism clientreport"
wait_for "$W/out.txt" "Client report saved"
grep -q "^hooks 33 of [0-9]* placed" "$W/home/logs/client.log" || fail "client report: hooks line wrong: $(head -5 "$W/home/logs/client.log")"
grep -q "^class net/minecraft/client/Minecraft: [0-9]* bytes" "$W/home/logs/client.log" || fail "client report: no Minecraft class"
grep -q "^  hook .*: ok$" "$W/home/logs/client.log" || fail "client report: no hooks listed"
echo "ok  client report only on /prism clientreport"

say "/gamedata"
wait_for "$L" "data off-thread"
grep -q "data off-thread refused" "$L" || fail "game data was read off the client thread"
grep -q "data names mcp true true" "$L" || fail "game names API"
grep -q "data hook props 0" "$L" || fail "hook handlers left in system properties"
grep -q "data me Tester 00000000-0000-0000-0000-000000000001 at 1.5,64.0,-2.5 health=18.0/20.0 food=17 xp=7 slot=2 mode=SURVIVAL held=1x minecraft:stone_sword stone sword team=Red/c" "$L" || fail "wrong local player"
grep -q "data world dim=0 time=6000 players=6" "$L" || fail "wrong world"
grep -q "data entities Player\[Tester listed\] Player\[Alice listed\] Player\[Bob listed\] Player\[x8f2ka91 unlisted npc\] Player\[5991968j5u listed npc\] Player\[k3j9x0q2m1 listed\] ArmorStand\[§bDiamond Generator\] Item\[4x minecraft:diamond diamond\] " "$L" || fail "wrong entities"
grep -q "data blocks minecraft:bed:2 at 10,64,0 | minecraft:air at 0,0,0" "$L" || fail "wrong blocks"
grep -q "data inventory size=36 0=48x minecraft:wool:14 wool 2=1x minecraft:stone_sword stone sword 35=1x minecraft:ender_pearl ender pearl 1=null" "$L" || fail "wrong inventory"
grep -q "data player Alice team=Red/c sneaking=true health=20.0 held=1x minecraft:diamond_sword Blade armor=\[1x minecraft:leather_helmet leather helmet, null, null, 1x minecraft:iron_boots iron boots\] dist=5.0" "$L" || fail "wrong other player"
grep -q "data player Bob team=Blue/9 sneaking=false health=6.0 held=null" "$L" || fail "wrong second player"
grep -q "data item minecraft:diamond_sword name=§bBlade enchanted=true lore=\[§7Sharp, §7Shiny\]" "$L" || fail "wrong item"
grep -q "data tab 5991968j5u 1 | k3j9x0q2m1 30 | §9§lB §9Bob §7\[1\] 80 | §6Alice the Great 40 | §c§lR §cTester 25 | Watcher 9 | " "$L" || fail "wrong tab list"
grep -q "data sidebar §e§lBED WARS \[§7Map: Lighthouse, §fDiamonds, §c§lR §cTester\]" "$L" || fail "wrong sidebar"
# a written book's pages: Hypixel's nick book is in your hand for a moment, opened by MC|BOpen, then your item is back
flag book "$(printf '%s\n' '{"text":"Page one"}' '{"text":"Two","clickEvent":{"action":"run_command","value":"/x y"}}')"
wait_for "$L" 'data book \[{"text":"Page one"}, {"text":"Two","clickEvent":{"action":"run_command","value":"/x y"}}\]'
HELD="data me Tester .* held=1x minecraft:stone_sword"
N=$(grep -c "$HELD" "$L")
say "/gamedata"
for _ in $(seq 1 50); do [ "$(grep -c "$HELD" "$L")" -gt "$N" ] && break; sleep 0.1; done
[ "$(grep -c "$HELD" "$L")" -gt "$N" ] || fail "the book stayed in your hand"
# a chat line with two buttons, each with its own hover (or none) and command
say "/buttons"
wait_for "$O" "Pick one §a\[Yes\] §c\[No\] HOVER{§7the line} BUTTON{§a\[Yes\]|§7Click for yes|RUN_COMMAND /hello yes} BUTTON{§c\[No\]||RUN_COMMAND /hello no}"
say "/nearby"   # the example plugin, sorted by distance, in team colours
wait_for "$O" "§cAlice §8- §7§e5 §7blocks, §e20 §7hp"
wait_for "$O" "§9Bob §8- §7§e29 §7blocks, §e6 §7hp"
grep -q "x8f2ka91 §8-" "$O" && fail "/nearby listed a server NPC"
grep -q "5991968j5u §8-" "$O" && fail "/nearby listed a Hypixel NPC that was in the tab list"
# Controls: using, clicking an NPC, eased turns (the shortest way, done once the server heard the look), the hotbar,
# and a server menu kept off the screen (read, clicked, a refused click confirmed, closed by the server)
say "/ctl use"
wait_for "$L" "ctl use true"
grep -q "GAME USE stone sword" "$O" || fail "useItem didn't use the held item"
say "/ctl npc"
wait_for "$L" "ctl interact true attack true id "
NPC=$(grep -o "ctl interact true attack true id [0-9]*" "$L" | tail -1 | awk '{print $NF}')
grep -q "GAME INTERACT_AT $NPC true" "$O" || fail "interact didn't click a point on the NPC"
grep -q "GAME INTERACT $NPC" "$O" || fail "interact didn't fall back to a plain interact"
grep -q "GAME SWING" "$O" || fail "attack didn't swing"
grep -q "GAME ATTACK $NPC" "$O" || fail "attack didn't attack the NPC"
say "/ctl turn 90 -30"
wait_for "$L" "ctl turned "
grep -q "ctl turned true yaw=90.0 pitch=-30.0 after>=true" "$L" || fail "turn: $(grep 'ctl turned' "$L" | tail -1)"
grep -q "SERVER GOT C05PacketPlayerLook 90.0 -30.0" "$O" || fail "the turn's look wasn't sent"
say "/ctl turn -170 0"
wait_for "$L" "ctl turned true yaw=190.0 pitch=0.0"   # 100 degrees on through 180, not 260 back
say "/ctl turn 0 0"
wait_for "$L" "ctl turned true yaw=360.0 pitch=0.0"
say "/ctl stop"
wait_for "$L" "ctl long turn false"
say "/ctl slot"
wait_for "$L" "ctl slot true now 4"
flag slot 2
say "/ctl menu"
wait_for "$L" "ctl waiting for a menu"
flag openmenu 1
wait_for "$L" "ctl menu 5 §8Play Bed Wars 27"
wait_for "$L" "ctl items §aMap Selector (Doubles) / minecraft:fireworks / null changed=true"
wait_for "$L" "ctl click true"
wait_for "$O" "SERVER GOT C0EPacketClickWindow 5 11 0 0 §aMap Selector (Doubles) 1"
wait_for "$O" "SERVER GOT C0FPacketConfirmTransaction 5 1 true"
wait_for "$L" "ctl closed true click false"
grep -E "GAME RECV .* (S2DPacketOpenWindow|S30PacketWindowItems|S2FPacketSetSlot|S2EPacketCloseWindow|S32PacketConfirmTransaction)" "$O" \
    && fail "a taken menu's packets reached the game"
grep -q "GAME SCREEN .*GuiChest" "$O" && fail "a taken menu showed"
flag openmenu 1   # nobody asked: the game gets it
wait_for "$O" "GAME RECV CLIENTBOUND S2DPacketOpenWindow"
echo "ok  controls: use, NPC clicks, eased shortest turns sent to the server, stop, hotbar, a menu kept off the screen"
grep -q "k3j9x0q2m1 §8- §7§e" "$O" || fail "/nearby skipped a real player whose name looks random"
echo "ok  game data: names API, you, inventory, players, entities, blocks, items, book pages, chat buttons, tab list order, sidebar, client thread only, example /nearby"

# tab list: the game draws it until a plugin column has a cell; then Prism draws it, with the column and the sort
tabframe() { awk '/GAME TAB start/{b=""; on=1; next} /GAME TAB end/{last=b; on=0; next} on{b=b $0 "\n"} END{printf "%s", last}' "$O"; }
tabkey() { local n; n=$(grep -c "GAME TAB end" "$O" || true); flag tab 1; for _ in $(seq 1 50); do [ "$(grep -c "GAME TAB end" "$O")" -gt "$n" ] && return 0; sleep 0.1; done; fail "tab list not drawn"; }
printf '{"off": ["aurora"]}\n' > "$W/home/config/prism.sources.json"   # no Aurora either (it stands in for a missing Hypixel key)
for _ in $(seq 1 50); do python3 -c 'import json,sys; s=json.load(open(sys.argv[1])); sys.exit(0 if any(x["id"]=="aurora" and not x["enabled"] for x in s.get("sources", s) if isinstance(x, dict)) else 1)' "$W/home/config/prism.sources.state.json" 2>/dev/null && break; sleep 0.1; done; sleep 0.5   # and a tick for Stats to drop its cells
tabkey   # Stats is on (the sidebar says Bed Wars) but has no Hypixel key: no cells, one hint
tabframe | grep -q "GAME TAB vanilla" || fail "the game didn't draw its own tab list with no columns"
wait_for "$O" "${TAG}§7§e⚠ §7Add your Hypixel key"
# a Hypixel key that Hypixel refuses (expired) counts as none: Aurora fills in
printf '{"off": ["aurora"], "keys": {"hypixel": "plain:%s"}}\n' "$(printf expiredkey | base64)" > "$W/home/config/prism.sources.json"
wait_for "$W/home/config/prism.sources.state.json" '"status": "key refused"'
printf '{"off": [], "keys": {"hypixel": "plain:%s"}}\n' "$(printf expiredkey | base64)" > "$W/home/config/prism.sources.json"
wait_for "$O" "Stats from Aurora.*your Hypixel key was refused.*out of date"
printf '{"off": ["aurora"]}\n' > "$W/home/config/prism.sources.json"   # Aurora off again, so Stats' columns can't come and go during this test
# wait (up to 5 s) until Stats has dropped the columns Aurora filled in, so only /tabcol's column is left
for _ in $(seq 1 25); do tabkey; tabframe | grep -q "GAME TAB vanilla" && break; sleep 0.2; done
tabframe | grep -q "GAME TAB vanilla" || fail "Stats kept its columns with Aurora off and no key"
# Ping needs no key: its column fills on its own, the others stay empty
say "/prism set stats tab.columns FKDR,Ping"
for _ in $(seq 1 60); do tabkey; tabframe | grep -q "GAME TEXT §e87 at" && break; sleep 0.2; done
F=$(tabframe)
echo "$F" | grep -q "GAME TEXT §e87 at" || fail "no Ping without a Hypixel key: $F"
echo "$F" | grep -q "GAME TEXT §8… at" && fail "columns that need a key look like they're loading: $F"
say "/prism set stats tab.columns Stars,FKDR,WLR,Finals,Wins"
for _ in $(seq 1 25); do tabkey; tabframe | grep -q "GAME TAB vanilla" && break; sleep 0.2; done
say "/tabcol"
wait_for "$L" "tab column set"
tabkey
F=$(tabframe)
echo "$F" | grep -q "GAME TAB vanilla" && fail "the game drew its own tab list over the columns"
echo "$F" | grep -q "GAME TEXT §7Probe at" || fail "no column heading"
echo "$F" | grep -q "GAME TEXT §a42 at" || fail "no column cell"
echo "$F" | grep -q "GAME TEXT Fake Server at" || fail "no tab list header"
ORDER=$(echo "$F" | grep "GAME TAB ping" | awk '{printf "%s ", $4}')
[ "$ORDER" = "5991968j5u k3j9x0q2m1 Bob Tester Alice Watcher " ] || fail "tab list order wrong: $ORDER"
say "/tabcol off"
wait_for "$L" "tab column removed"
tabkey
tabframe | grep -q "GAME TAB vanilla" || fail "the game's tab list didn't come back"
# a plugin's own rows: only those, in its order; someone unlisted stays only with a text; then everyone again
flag belowname "$(printf '%s\n' "Tester 20" "Bob 9" "FarAway 3")"
say "/tabrows"
wait_for "$L" "tab rows set nobody=null below={Bob=9, FarAway=3, Tester=20}"
tabkey
F=$(tabframe)
[ "$(echo "$F" | grep "GAME TAB ping" | awk '{printf "%s ", $4}')" = "Bob Tester " ] || fail "tab rows wrong: $F"
[ "$(echo "$F" | grep "GAME TEXT" | sed 's/GAME TEXT //; s/ at .*//' | tr '\n' '|')" = "Fake Server|§fOne|§fTwo|§eTitle|Bob|§7Opponents|§8Gone|§aYou|" ] || fail "tab row texts wrong: $F"
flag belowname " "
say "/tabrows off"
wait_for "$L" "tab rows gone"
tabkey
tabframe | grep -q "GAME TAB vanilla" || fail "everyone didn't come back after a plugin's rows"
# with no columns (a lobby), Prism still draws the tab to take Hypixel's ads out of the header and footer (Visuals, on by default)
flag tabheader "$(printf '\n§bYou are playing on §e§lMC.HYPIXEL.NET\n')"
flag tabfooter "$(printf '§eLobby line\n\n§aRanks, Boosters & MORE! §c§lSTORE.HYPIXEL.NET')"
tabkey
F=$(tabframe)
echo "$F" | grep -q "GAME TAB vanilla" && fail "the game drew its own tab list with Hypixel's ads in it"
echo "$F" | grep -q "HYPIXEL.NET" && fail "an ad line still shows: $F"
echo "$F" | grep -q "GAME TEXT §eLobby line at" || fail "the rest of the footer went too: $F"
# Visuals' tab options: the game stats line, your own words, no ping, see-through backgrounds
flag tabfooter "$(printf '§bKills: §e3 §bFinal Kills: §e1 §bBeds Broken: §e0\n§eLobby line')"
say "/prism set visuals tab.stats on" "/prism set visuals tab.hide lobby" "/prism set visuals tab.ping off" "/prism set visuals tab.opacity 50"
wait_for "$W/home/config/visuals.json" '"tab.opacity": 50'
tabkey
F=$(tabframe)
echo "$F" | grep -q "Final Kills" && fail "the game stats line still shows: $F"
echo "$F" | grep -q "Lobby line" && fail "a line with a hidden word still shows: $F"
echo "$F" | grep -q "GAME TAB ping" && fail "ping bars still drawn with Ping off"
say "/tabrows off"   # another plugin is done hiding the bars: Visuals' Ping off still counts
sleep 0.3; tabkey
tabframe | grep -q "GAME TAB ping" && fail "another plugin's ping(true) undid Visuals' Ping off"
echo "$F" | grep -q "GAME RECT 10ffffff" || fail "rows not at half opacity: $F"
say "/prism set visuals tab.stats off" "/prism set visuals tab.hide ," "/prism set visuals tab.ping on" "/prism set visuals tab.opacity 100"
wait_for "$W/home/config/visuals.json" '"tab.opacity": 100'
# Hypixel's footer while you're nicked (from a recording): blank, the nick line, a " " spacer, the ad; only the nick line is left
flag tabfooter "$(printf '\n§fYou are currently §cNICKED (in games only)\n \n§aRanks, Boosters & MORE! §c§lSTORE.HYPIXEL.NET')"
tabkey
F=$(tabframe)
echo "$F" | grep -q "GAME TEXT §fYou are currently §cNICKED (in games only) at" || fail "the nick line went: $F"
[ "$(echo "$F" | grep -c "GAME TEXT  *at")" = 0 ] || fail "blank footer lines left around the nick line: $F"
flag tabheader "Fake Server"
flag tabfooter ""
tabkey
tabframe | grep -q "GAME TAB vanilla" || fail "the game's tab list didn't come back without ads"
printf '{"off": []}\n' > "$W/home/config/prism.sources.json"
grep -q "tab list.*fail\|TabRenderer" "$L" && fail "tab renderer errors in the log"
echo "ok  tab list: game's own until a column has cells, plugin column, heading, sort within a team, back to the game's, ads hidden without columns, tab options"

# settings
C="$W/home/config"
wait_for "$C/hooktest.schema.json" '"key": "general.speed"'
grep -q '"min": 0.5' "$C/hooktest.schema.json" || fail "schema has no slider range"
grep -q '"labels": \["Fast", "Slow"\]' "$C/hooktest.schema.json" || fail "schema has no choice labels"
grep -q '"default": "#FFB37DFF"' "$C/hooktest.schema.json" || fail "schema colour default wrong"
grep -q '"type": "picks"' "$C/hooktest.schema.json" || fail "schema has no picks"
grep -q "settings at enable speed=1.0 mode=Fast count=3 flag=true name=steve bind=54 color=ffb37dff" "$L" || fail "defaults wrong"
say "/prism set hooktest general.speed 3.6" "/prism set hooktest general.mode slow" "/prism set hooktest general.count 99" "/prism set hooktest general.flag maybe"
wait_for "$L" "setting general.count = 10"
grep -q "setting general.speed = 3.5" "$L" || fail "slider not stepped (3.6 -> 3.5)"
grep -q "setting general.mode = Slow" "$L" || fail "choice not set by name"
say "/prism set hooktest general.cols gamma, beta, alpha"
wait_for "$L" "setting general.cols = \[Gamma, Beta\]"   # at most 2, in the order given
grep -q "${TAG}§7Speed §8» §7§f3.5" "$O" || fail "/prism set didn't answer"
grep -q "${TAG}§7§cFlag: use on or off" "$O" || fail "bad value not rejected"
wait_for "$C/hooktest.json" '"general.count": 10'
grep -q '"general.mode": "SLOW"' "$C/hooktest.json" || fail "choice not saved by name"
# the desktop app edits the file
sed -i 's/"general.speed": 3.5/"general.speed": 2.0, "general.name": "alex"/' "$C/hooktest.json"
wait_for "$L" "setting general.name = alex"
wait_for "$L" "setting general.speed = 2.0"
touch "$C/actions/hooktest@general.ping"
wait_for "$L" "button pressed on Client thread"
say "/prism settings hooktest"
wait_for "$O" "${TAG}§7§8├ §7Speed §8- §7§f2.0 HOVER{§7Change it with|§e/prism set hooktest general.speed <value>}"
say "/prism off hooktest"
wait_for "$O" "${TAG}§7Disabled §fHookTest"
grep -q '"disabled": \["hooktest"\]' "$C/prism.json" || fail "off not saved"
set_disabled "$C/prism.json" '[]'   # the desktop app turns it back on
wait_for "$O" "${TAG}§7Enabled §fHookTest"
wait_for "$L" "settings at enable speed=2.0 mode=Slow count=10 flag=true name=alex"
say "/prism plugins"
wait_for "$O" "Plugins §8(2) §8» §7§aExample"
grep -q "Built in §8» §7§aStats§7, §aNicks§7, §aBlacklist Tags§7, §aPregame§7, §aAnticheat§7, §aHelpers§7, §aVisuals$" "$O" || fail "/prism list didn't show the built-ins (Stats, Nicks, Blacklist Tags, Pregame, Anticheat, Helpers, Visuals) on their own line"
# Pregame's sniper finder: an empty sniper list says how to fill it
say "/sniper"
wait_for "$O" "${TAG}§7No snipers yet"
echo "ok  settings: schema, /prism set, clamping, saving, app edits and buttons, plugins on/off, values kept"
# features that are off by default but tested below
say "/prism set helpers timers.events true" "/prism set helpers strip.upgrades true" "/prism set helpers strip.team true" \
    "/prism set helpers shop.middle true" "/prism set lobby parties.leaves true" "/prism set stats pregame.talk true" \
    "/prism set visuals cleaner.short true" "/prism set visuals chat.heads true" "/prism set visuals game.hotbar true" \
    "/prism set nicks general.blocks true" "/prism set nicks general.tags true" \
    "/prism set tags general.above true" "/prism set tags general.dcstart true" "/prism set tags alerts.tagged-party true"
wait_for "$O" "${TAG}§7Disconnects at game start §8» "

# in-game menu
flag type "/server-cmd typed"
wait_for "$O" "SERVER GOT C01PacketChatMessage /server-cmd typed"
flag type "/prism"
screen_is prism.core.menu.PrismScreen
wait_for "$L" "INFO \[menu\] opened$"   # bug reports say whether the menu opened
grep -q "FORGE MOD COMMAND" "$O" && fail "a Forge mod's /prism ran instead of Prism's"
grep -q "GAME HISTORY /prism" "$O" || fail "/prism not added to the chat history"
grep -q "can't open the menu\|menu drawing failed\|closing the menu failed" "$L" && fail "menu errors in the log"
click_on "page:hooktest"
click_on "hooktest/general.flag"
wait_for "$L" "setting general.flag = false"
click_on "page:prism"
grep -q '"key": "menu.key"' "$C/prism.settings.schema.json" || fail "no schema for Prism's own settings"
click_on "prism/menu.theme"   # opens the list of themes
click_on "prism/menu.theme#Midnight"
wait_for "$C/prism.settings.json" '"menu.theme": "Midnight"'
click_on "prism/menu.theme<"   # the arrows step back and forward
wait_for "$C/prism.settings.json" '"menu.theme": "Neon"'
click_on "prism/menu.theme<"
wait_for "$C/prism.settings.json" '"menu.theme": "Classic"'
click_on "prism/menu.layout#Drawer"   # the drawer layout: pages as rows, settings open under them
wait_for "$C/prism.settings.json" '"menu.layout": "Drawer"'
flag mouse "320 150"; for _ in 1 2 3 4 5 6; do flag wheel -120; sleep 0.2; done; sleep 0.5   # HookTest's row is at the bottom: bring it fully into view
click_on "page:hooktest"
for _ in $(seq 1 50); do hit "hooktest/general.flag" > /dev/null && break; sleep 0.1; done
flag mouse "320 150"; sleep 0.3   # the drawer is short on this small screen: scroll the settings into view
for _ in $(seq 1 8); do FY=$(hit "hooktest/general.flag" | awk '{print $2}' || true); [ -n "$FY" ] && [ "$FY" -le 205 ] && break; flag wheel -120; sleep 0.3; done
flag mouse "200 120"
click_on "hooktest/general.flag"
wait_for "$L" "setting general.flag = true"
click_on "drawer:catalog"   # Get plugins in the footer
for _ in $(seq 1 50); do hit "card:example" >/dev/null && break; sleep 0.1; done
hit "card:example" >/dev/null || fail "Get plugins not shown in the drawer"
click_on "drawer:catalog"   # Back
click_on "page:prism"   # opens Prism's settings (and closes HookTest's)
for _ in $(seq 1 50); do hit "prism/chat.pluginMessages" > /dev/null && break; sleep 0.1; done
flag mouse "320 150"; sleep 0.3   # scroll the row above the footer
for _ in $(seq 1 10); do FY=$(hit "prism/chat.pluginMessages" | awk '{print $2}' || true); [ -n "$FY" ] && [ "$FY" -le 190 ] && break; flag wheel -120; sleep 0.3; done
flag mouse "200 120"
click_on "prism/chat.pluginMessages"
wait_for "$C/prism.settings.json" '"chat.pluginMessages": false'
sed -i 's/"menu.layout": "Drawer"/"menu.layout": "Sidebar"/' "$C/prism.settings.json"   # the app switches it back
for _ in $(seq 1 50); do hit "page:prism" >/dev/null && break; sleep 0.1; done
flag mouse "90 150"; sleep 0.3   # the page list scrolls on this small screen
for _ in $(seq 1 16); do hit "page:catalog" >/dev/null && break; flag wheel -120; sleep 0.3; done   # only the sidebar lists it
flag mouse "200 120"
hit "page:catalog" >/dev/null || fail "the layout didn't switch back to the sidebar"
flag mouse "90 150"; flag wheel 360; flag mouse "200 120"   # and back to the top
flag key 1   # Esc
screen_is null
flag bind 157   # the menu key (right ctrl) while playing
screen_is prism.core.menu.PrismScreen
grep -q "GAME KEY 157 true" "$O" && fail "the menu key reached the game's keybinds"
grep -q "GAME PRESS 157" "$O" && fail "the menu key counted as a press in the game"
flag key 157   # the menu key again closes it
screen_is null
flag hold 157   # a client that keeps the key from the game's keybinds: read from the keyboard
screen_is prism.core.menu.PrismScreen
flag key 1
screen_is null
# another tool reloading the game's main class drops Prism's tick hook (no menu key, no /prism menu):
# Prism sees frames without ticks, puts its hooks back, and the menu opens again
mkdir -p "$W/ragent"; javac -d "$W/ragent" "$ROOT/tests/retransform-agent/RetransformAgent.java"
(cd "$W/ragent" && jar cfm "$W/retransform.jar" "$ROOT/tests/retransform-agent/MANIFEST.MF" .)
jcmd $GAME JVMTI.agent_load "$W/retransform.jar" net.minecraft.client.Minecraft >/dev/null
wait_for "$O" "RETRANSFORMED net.minecraft.client.Minecraft"
wait_for "$L" "the tick hook stopped"
wait_for "$L" "hook tick: put back"
wait_for "$L" "put [1-9][0-9]* hook(s) back"
flag type "/prism"
screen_is prism.core.menu.PrismScreen
flag key 1
screen_is null
set_disabled "$C/prism.json" '["hooktest"]'   # the app turns it off: only the log hears about it
wait_for "$L" "\] Disabled HookTest"
[ "$(grep -c 'Disabled §fHookTest' "$O")" = 1 ] || fail "plugin messages still shown in chat when turned off"
sed -i 's/"chat.pluginMessages": false/"chat.pluginMessages": true/' "$C/prism.settings.json"   # the app turns them back on
sleep 1.5
set_disabled "$C/prism.json" '[]'
for _ in $(seq 1 50); do [ "$(grep -c 'Enabled §fHookTest' "$O")" = 2 ] && break; sleep 0.1; done
[ "$(grep -c 'Enabled §fHookTest' "$O")" = 2 ] || fail "plugin messages not back on after the app turned them on"
echo "ok  in-game menu: /prism beats a Forge mod's /prism, pages, switches, Esc, menu key (also when the client hides it), hooks put back after another tool reloads the game's class, Prism settings, theme, drawer layout"

# HUD editor: /prism hud, the example plugin's piece, hide, drag, Done; the menu's Edit HUD button
say "/prism hud"
screen_is prism.core.menu.PrismScreen
xy=""; for _ in $(seq 1 50); do xy=$(hit "hud/example/timer") && break; sleep 0.1; done; [ -n "$xy" ] || fail "no example piece in the HUD editor"
flag rclick "$xy"
wait_for "$C/prism.hud.json" '"shown": false'
flag rclick "$xy"
wait_for "$C/prism.hud.json" '"shown": true'
set -- $xy
flag drag "$1 $2 $(($1 - 180)) $(($2 - 105))"
wait_for "$C/prism.hud.json" '"anchor": "CENTER"'
click_on "hud/done"
screen_is null
grep -q 'HUD piece\|HUD editor drawing failed\|can.t open the HUD editor' "$L" && fail "HUD errors in the log"
say "/prism menu"
screen_is prism.core.menu.PrismScreen
click_on "page:prism"
seek "prism/hud.edit"   # down to the HUD section, until the button is on screen in the latest layout
click_on "prism/hud.edit"
for _ in $(seq 1 50); do hit "hud/done" > /dev/null && break; sleep 0.1; done; hit "hud/done" > /dev/null || fail "Edit HUD didn't open the editor"
flag key 1
screen_is null
echo "ok  HUD editor: pieces, hide, drag to a new anchor, Done, Edit HUD button"

# alerts: card (shared per player), chat, one sound per burst, party chat; the Alerts table in the menu
grep -q "alerts section refused" "$L" || fail "a plugin could take the alerts section"
grep -q '"columns": \["Card", "Chat", "Sound", "Party chat"\]' "$C/hooktest.schema.json" || fail "no alert table in the schema"
say "/alert"
wait_for "$L" "card shown: Steve \[Probe first\]"
wait_for "$O" "CHAT\[Client thread\]: ${TAG}§.Steve §7first"
wait_for "$O" "GAME SOUND minecraft:note.pling 1.0 on Client thread"
wait_for "$O" "SERVER GOT C01PacketChatMessage /pc \[Prism\] steve party$"
wait_for "$L" "card shown: - \[Probe no player\]"
wait_for "$O" "CHAT\[Client thread\]: §eown line"
grep -q "card shown: steve" "$L" && fail "alerts about the same player didn't share a card"
[ "$(grep -c 'GAME SOUND' "$O")" = 1 ] || fail "a burst of alerts played more than one sound"
say "/prism menu"
screen_is prism.core.menu.PrismScreen
click_on "page:hooktest"
for _ in $(seq 1 50); do hit "hooktest/general.flag" > /dev/null && break; sleep 0.1; done
seek "hooktest/alerts.probe-chat"   # down to the Alerts table
click_on "hooktest/alerts.probe-chat"
wait_for "$C/hooktest.json" '"alerts.probe-chat": false'
flag key 1
screen_is null
say "/alert"
wait_for "$L" "alert routes probe chat=false party=false"
sleep 0.3
[ "$(grep -c "${TAG}§.Steve" "$O")" = 1 ] || fail "Probe's chat line still sent after it was turned off"
grep -q "alert.*failed\|sounds not available\|can.t play sound" "$L" && fail "alert errors in the log"
echo "ok  alerts: cards shared per player, chat, sound, party chat, the Alerts table in the menu"

# sources and keys: the app saves a key, the game tests it; requests carry it; off; a key typed in the menu
grep -q "source host change refused" "$L" || fail "a source's host could be changed"
wait_for "$C/prism.sources.state.json" '"id": "local"'
grep -A12 '"id": "local"' "$C/prism.sources.state.json" | grep -q '"hasKey": false' || fail "local source shown with a key"
say "/src"
wait_for "$L" "src 0  no key on "
printf '{"keys": {"local": "plain:%s"}}\n' "$(printf goodkey | base64)" > "$C/prism.sources.json"   # as the app saves it
wait_for "$C/prism.sources.state.json" '"status": "works"'
say "/src"
wait_for "$L" "src 200 data x=1 key=good  on "
say "/prism menu"
screen_is prism.core.menu.PrismScreen
click_on "page:prism.sources"
seek "prism.sources/local.key"
click_on "prism.sources/local.on"
wait_for "$C/prism.sources.json" '"off": \["local"\]'
say "/src"
wait_for "$L" "src 0  turned off on "
click_on "prism.sources/local.on"
wait_for "$C/prism.sources.json" '"off": \[\]'
click_on "prism.sources/local.key"
flag chars "badkey"
flag key 28
wait_for "$C/prism.sources.json" "plain:$(printf badkey | base64)"
wait_for "$C/prism.sources.state.json" '"status": "key refused"'
flag key 1
screen_is null
grep -q "badkey\|goodkey" "$L" && fail "a key reached the log"
echo "ok  sources and keys: app-saved key tested, key added to requests, turned off, key typed in the menu, host fixed"

# built-in Stats with a Hypixel key: looks up the real players in tab (version 4 UUIDs only) and fills its columns
printf '{"keys": {"hypixel": "plain:%s"}}\n' "$(printf hypkey | base64)" > "$C/prism.sources.json"
for _ in $(seq 1 50); do tabkey; tabframe | grep -q "GAME TEXT §a3.00 at" && break; sleep 0.2; done
F=$(tabframe)
echo "$F" | grep -q "GAME TEXT §7Lvl at" || fail "no Stats heading"
echo "$F" | grep -q "GAME TEXT §f\[§f1§f0§f5§f✫§f\] at" || fail "no stars cell (105, white)"
echo "$F" | grep -q "GAME TEXT §a3.00 at" || fail "no FKDR cell"
echo "$F" | grep -q "GAME TEXT §72.00 at\|GAME TEXT §[0-9a-f]2.00 at" || fail "no WLR cell"
grep -q "hypkey" "$L" && fail "the Hypixel key reached the log"
# Hypixel's health in tab: green, yellow from 12, red from 5
flag tabhealth "$(printf '%s\n' "Tester 20" "Bob 9" "Alice 4")"
for _ in $(seq 1 30); do tabkey; tabframe | grep -q "GAME TEXT §c4 at" && break; sleep 0.1; done
F=$(tabframe)
echo "$F" | grep -q "GAME TEXT §a20 at" || fail "full health not green: $F"
echo "$F" | grep -q "GAME TEXT §e9 at" || fail "half health not yellow: $F"
echo "$F" | grep -q "GAME TEXT §c4 at" || fail "low health not red: $F"
flag tabhealth " "
echo "ok  built-in Stats: looks up players in tab with your Hypixel key, stars, FKDR and WLR columns, health coloured"
# loaded in a lobby (the Mod API hasn't said where you are): its sidebar says BED WARS too, but no stats there
flag sidebar "§fTokens: §a5,000"
for _ in $(seq 1 30); do tabkey; tabframe | grep -q "GAME TEXT §7Lvl at" || break; sleep 0.2; done
tabframe | grep -q "GAME TEXT §7Lvl at" && fail "stats in a lobby's tab list: $(tabframe)"
flag sidebarremove "§fTokens: §a5,000"
for _ in $(seq 1 30); do tabkey; tabframe | grep -q "GAME TEXT §7Lvl at" && break; sleep 0.2; done
tabframe | grep -q "GAME TEXT §7Lvl at" || fail "stats didn't come back once the sidebar was a game's again"
echo "ok  no stats in a lobby before the Mod API says where you are"

# name tags: a client that draws names its own way (Lunar): the Stats line goes where the name is, after the world
flag ownlabels 1
wait_for "$O" "GAME OWN NAME"
wait_for "$O" "GAME LABELS end"
grep -q "GAME LABEL §f\[§f1§f0§f5§f✫§f\] §7FKDR §a3.00 at y=0.28" "$O" || fail "no stats line where Lunar draws the name"
[ "$(grep -c 'GAME LABEL .*FKDR' "$O")" = 1 ] || fail "stats lines drawn twice, or above someone without stats"
grep -q "drawn after the world" "$L" || fail "no log line for lines drawn after the world"
grep -q "GAME TEXTURE unbound" "$O" || fail "after drawing lines outside the game's own pass, the game's texture state wasn't set again"
grep -q "GAME LABEL .*(bright through walls)" "$O" && fail "a line above a name was drawn after the depth was cleared (bright through walls)"
# with the game's labels: just above the player's name; nobody without stats gets one
flag labels 1
for _ in $(seq 1 25); do [ "$(grep -c 'GAME LABELS end' "$O")" -ge 2 ] && break; sleep 0.2; done
grep -q "GAME LABEL §f\[§f1§f0§f5§f✫§f\] §7FKDR §a3.00 at y=64.28" "$O" || fail "no stats line above k3j9x0q2m1's name"
grep -q "GAME LABEL k3j9x0q2m1 at y=64.00" "$O" || fail "the name tag itself moved"
[ "$(grep -c 'GAME LABEL .*FKDR' "$O")" = 2 ] || fail "a stats line above someone without stats"
grep -q "drawn with the game's name labels" "$L" || fail "no log line for name labels"
# that client in a Hypixel game, where every name is hidden: no lines either
flag hiddenlabels 1
for _ in $(seq 1 25); do [ "$(grep -c 'GAME LABELS end' "$O")" -ge 3 ] && break; sleep 0.2; done
[ "$(grep -c 'GAME LABELS end' "$O")" -ge 3 ] || fail "no frame with hidden names"
[ "$(grep -c 'GAME LABEL .*FKDR' "$O")" = 2 ] || fail "a stats line above a player whose name the game hid"
grep -q "name tags on this client" "$L" && fail "name tag errors in the log"
echo "ok  name tags: stats line above the name (with the game's labels, and after the world), none where the game hid names"

# pregame (the sidebar is waiting): the first time someone talks, their stats go in chat, once each
flag sidebar "§fWaiting..."
hear "§cUsage: /party chat <message>" "[MVP+] k3j9x0q2m1: hi" "§a[VIP] Nobody_Here§f: hey" "[MVP+] k3j9x0q2m1: hello again" "Tester: me"
wait_for "$O" "${TAG}§7§f\[§f1§f0§f5§f✫§f\] §.k3j9x0q2m1 §8- §aFKDR: §a3.00 §2WLR: §22.00 §7WS: §74"
for _ in $(seq 1 60); do grep -q "card shown: Nobody_Here \[Nick is nicked\]" "$L" && break; sleep 0.2; done
grep -q "card shown: Nobody_Here \[Nick is nicked\]" "$L" || fail "a pregame talker who isn't an account wasn't called a nick"
sleep 0.5
grep -q "Nobody_Here §8-" "$O" && fail "Stats also wrote a line for a nick"
grep -q "card shown: Usage \|§.Usage §8- " "$O" "$L" && fail "Hypixel's red Usage line was taken for a player talking"
grep -q "card shown: k3j9x0q2m1 \[Nick" "$L" && fail "a real account called a nick in pregame"
[ "$(grep -c '\] §.k3j9x0q2m1 §8- §aFKDR' "$O")" = 1 ] || fail "pregame stats sent twice for one player"
grep -q "§.Tester §8- " "$O" && fail "pregame stats for yourself"
echo "ok  pregame: stats in chat when someone talks, once each, not for yourself; talkers who aren't accounts are nicks"

# /player: a window with someone's stats; your party (only on Hypixel); a guild's top members; nicks; Esc closes
panel_has() { for _ in $(seq 1 50); do grep -q "$1" "$L" && return 0; sleep 0.1; done; fail "the window never showed '$1'"; }
say "/player k3j9x0q2m1"
screen_is prism.core.menu.PrismScreen
panel_has "panel/text §f\[§f1§f0§f5§f✫§f\] §7k3j9x0q2m1 | Index 945  ·  "
panel_has "panel/text .*| §fOverall | §a3.00 | §22.00 "
grep -q "panel/title k3j9x0q2m1" "$L" || fail "the window's title isn't the player"
click_on "panel/close"
screen_is null
say "/player guild k3j9x0q2m1"
screen_is prism.core.menu.PrismScreen
panel_has "panel/title Testers \[TST\]"
panel_has "panel/text Level 2  ·  2 members  ·  Top this week | Player | GEXP | FKDR | WLR | §f\[§f1§f0§f5§f✫§f\] §7k3j9x0q2m1 | §e1,500 | §a3.00 | §22.00 | §8? | §e50 "
say "/player party"
panel_has "panel/text Only works on Hypixel"
say "/player Nobody_Here"
panel_has "panel/text Nobody_Here isn't an account (nicked?)"
flag key 1
screen_is null
grep -q "window failed\|window's plugin failed" "$L" && fail "window errors in the log"
echo "ok  /player: a player's stats by mode, a guild's top members, party only on Hypixel, nicks, close button and Esc"

# settings search: type in the box, change a setting from the results; Esc clears; typing starts a search
PM=false; grep -q '"chat.pluginMessages": false' "$C/prism.settings.json" && PM=true
say "/prism menu"
screen_is prism.core.menu.PrismScreen
click_on "search"
flag chars "plugin mess"
click_on "prism/chat.pluginMessages"   # shown in the results, changed there
wait_for "$C/prism.settings.json" "\"chat.pluginMessages\": $PM"
hit "prism/menu.theme" >/dev/null && fail "search shows settings that don't match"
click_on "prism/chat.pluginMessages"   # back as it was
wait_for "$C/prism.settings.json" "\"chat.pluginMessages\": $([ $PM = true ] && echo false || echo true)"
flag key 1   # Esc clears the search, the menu stays
for _ in $(seq 1 50); do hit "search:clear" >/dev/null || break; sleep 0.1; done
hit "search:clear" >/dev/null && fail "Esc didn't clear the search"
screen_is prism.core.menu.PrismScreen
flag chars "local"   # typing with nothing focused starts a search; sources are found too
click_on "result:prism.sources:local"
seek "prism.sources/local.key"
click_on "prism.sources/local.on"   # opened Sources and keys
wait_for "$C/prism.sources.json" '"off": \["local"\]'
click_on "prism.sources/local.on"
wait_for "$C/prism.sources.json" '"off": \[\]'
flag key 1
screen_is null
# picks: chips numbered in the order picked; click takes one out or adds it at the end (at most 2)
flag type "/prism"
screen_is prism.core.menu.PrismScreen
flag chars "test picks"
click_on "hooktest/general.cols#Alpha"   # full (Gamma, Beta): nothing happens
click_on "hooktest/general.cols#Gamma"
wait_for "$L" "setting general.cols = \[Beta\]"
click_on "hooktest/general.cols#Alpha"
wait_for "$L" "setting general.cols = \[Beta, Alpha\]"
grep -q "setting general.cols = \[Gamma, Beta, Alpha\]\|general.cols = \[Alpha, Gamma\|general.cols = \[Gamma, Beta, " "$L" && fail "picked more than allowed"
wait_for "$C/hooktest.json" '"general.cols": \["Beta", "Alpha"\]'   # saved in order
# live picks: the plugin's options, click to pick; a pick stays a chip when it's no longer an option
grep -q '"options": \["Kai", "Jake"\]' "$C/hooktest.schema.json" || fail "live picks' options not in the schema"
flag key 1
flag chars "live picks"
click_on "hooktest/general.live#Kai"
wait_for "$L" "setting general.live = \[Kai\]"
flag key 1
flag key 1
screen_is null
say "/liveopts Jake Sam"
wait_for "$L" "live options \[Jake, Sam, Kai\]"
wait_for "$C/hooktest.schema.json" '"options": \["Jake", "Sam", "Kai"\]'
say "/prism set hooktest general.live kai,Zed"
wait_for "$L" "setting general.live = \[Kai, Zed\]"
echo "ok  settings search: results change settings, Esc clears, typing starts a search, sources found"

# session: games read from the server's lines and titles (no requests); Duels columns in a Duels game; /session; reset
SJ=$(find "$W/home" -name session.json -path '*builtin-stats*' 2>/dev/null | head -1)
[ -n "$SJ" ] || SJ=$(find "$W/home" -name session.json 2>/dev/null | head -1)
[ -n "$SJ" ] || fail "no session file (the session didn't start when you joined)"
flag location "mini1A BEDWARS - BEDWARS_EIGHT_ONE Lighthouse"
wait_for "$L" "location .*BEDWARS_EIGHT_ONE"
flag system "$(printf '%s\n' "Steve was killed by Tester." "Protect your bed and destroy the enemy beds." "Steve was killed by Tester." \
    "Alex was knocked into the void by Tester. FINAL KILL!" "Tester was killed by Steve." "BED DESTRUCTION > Blue Bed was dismantled by Tester!" \
    "BED DESTRUCTION > Your Bed was destroyed by Steve!" "[MVP+] Steve: Tester was killed by me." "Steve disconnected.")"
wait_for "$L" "chat recv SYSTEM Steve disconnected."   # chat events come on the client thread a moment later: the title mustn't beat them
flag title "§6§lVICTORY!"
wait_for "$SJ" '"win"'
python3 - "$SJ" <<'PY' || fail "wrong Bed Wars game: $(cat "$SJ")"
import json, sys
g = json.load(open(sys.argv[1]))["games"][0]
assert (g["kind"], g["result"], g["kills"], g["finals"], g["deaths"], g["beds"], g["bedsLost"]) == ("bedwars", "win", 1, 1, 1, 1, 1), g
PY
flag location "mini2B DUELS - DUELS_CLASSIC_DUEL Arena"
wait_for "$L" "location .*DUELS_CLASSIC_DUEL"
for _ in $(seq 1 50); do tabkey; tabframe | grep -q "GAME TEXT §[0-9a-f]2.60 at" && break; sleep 0.2; done
F=$(tabframe)
echo "$F" | grep -q "GAME TEXT §[0-9a-f]2.60 at" || fail "no overall Duels WLR cell (130 W / 50 L): $F"
echo "$F" | grep -q "Rookie II" || fail "no Duels title cell (Rookie II, 130 wins overall): $F"
flag system "Tester was killed by Steve."
flag title "GAME OVER!"
wait_for "$SJ" '"duels"'
python3 - "$SJ" <<'PY' || fail "wrong Duels game: $(cat "$SJ")"
import json, sys
g = json.load(open(sys.argv[1]))["games"][1]
assert (g["kind"], g["result"], g["deaths"], g["mode"]) == ("duels", "loss", 1, "DUELS_CLASSIC_DUEL"), g
PY
flag location "lobby3 DUELS lobby3 LOBBY -"
wait_for "$L" "location .*lobby3"
say "/session"
screen_is prism.core.menu.PrismScreen
panel_has "panel/title Session"
panel_has "panel/text Since .*BED WARS .*1 game | WLR | 1.00 | 1 W  /  0 L | FKDR | 1.00 | 1  /  0 | KDR | 1.00 | 1  /  1 | Beds | 1 | 1 lost | 1.00 | 0 | FKDR after each game"
panel_has "panel/text .*DUELS .*1 game | WLR | 0.00 | 0 W  /  1 L | KDR | 0.00 | 0  /  1 | Streak | 0 | now | Best streak | 0 | this session"
flag key 1
screen_is null
say "/session reset"
wait_for "$O" "${TAG}§7Session reset"
wait_for "$SJ" '"games": *\[ *\]'
grep -q "session file unreadable\|can't save the session" "$L" && fail "session file errors in the log"
echo "ok  session: games from the server's lines and titles, Duels columns, /session window with graphs, reset"

# tab editor: an example tab list; drag a column, its x takes it out, + Add lists the rest, Guild asks first
say "/prism menu"
screen_is prism.core.menu.PrismScreen
click_on "page:stats"
inview() { awk '/menu layout$/{b=""; on=1; next} /^menu layout end/{last=b; on=0; next} on{b=b $0 "\n"} END{printf "%s", last}' "$L" \
    | awk -v id="$1" '$1==id && $3+$5 <= 190{f=1} END{exit !f}'; }
for _ in $(seq 1 12); do inview "stats/tab.columns#Wins" && break; flag wheel -120; sleep 0.3; done   # the example tab list fully in view
inview "stats/tab.columns#Wins" || fail "no example tab list on the Stats page"
set -- $(hit "stats/tab.columns#Stars") $(hit "stats/tab.columns#Wins")
flag drag "$1 $2 $(($3 + 4)) $2"   # Stars dropped past Wins
wait_for "$C/stats.json" '"tab.columns": \["FKDR", "WLR", "Finals", "Wins", "Stars"\]'
sleep 0.3
flag mouse "$(hit "stats/tab.columns#FKDR")"
click_on "stats/tab.columns#FKDR.x"
wait_for "$C/stats.json" '"tab.columns": \["WLR", "Finals", "Wins", "Stars"\]'
click_on "stats/tab.columns+"
click_on "stats/tab.columns+Network level"
wait_for "$C/stats.json" '"tab.columns": \["WLR", "Finals", "Wins", "Stars", "Network level"\]'
click_on "stats/tab.columns+"
click_on "stats/tab.columns+Guild"
click_on "stats/tab.columns+Guild:cancel"   # asks first: cancel adds nothing
sleep 0.5
grep -q '"Guild"' "$C/stats.json" && fail "Guild added without asking"
click_on "stats/tab.columns+Guild"   # cancel goes back to the list
click_on "stats/tab.columns+Guild:ok"
wait_for "$C/stats.json" '"tab.columns": \["WLR", "Finals", "Wins", "Stars", "Network level", "Guild"\]'
for col in Karma "Achievement points" Quests "First login"; do   # up to 10
  click_on "stats/tab.columns+"
  click_on "stats/tab.columns+$col"
  wait_for "$C/stats.json" "\"$col\"\]"
done
sleep 0.4
hit "stats/tab.columns+" >/dev/null && fail "+ Add still offered with 10 columns"
sed -i 's/, "Karma", "Achievement points", "Quests", "First login"\]/]/' "$C/stats.json"   # the app takes them out again
for _ in $(seq 1 50); do hit "stats/tab.columns+" >/dev/null && break; sleep 0.1; done
hit "stats/tab.columns+" >/dev/null || fail "+ Add not back after columns were taken out"
hit "stats/duels.tab+" >/dev/null && fail "Duels settings shown before Show"
seek "stats/duels:fold"   # fully in view, not just its top
click_on "stats/duels:fold"
for _ in $(seq 1 25); do sleep 0.3; hit "stats/duels.tab+" >/dev/null && break; flag wheel -120; done
hit "stats/duels.tab+" >/dev/null || fail "Duels settings not shown after Show"
flag key 1
screen_is null
grep -q '"columns"' "$C/stats.schema.json" || fail "no column options in the schema"
grep -q '"folded": true' "$C/stats.schema.json" || fail "Duels and SkyWars not folded in the schema"
grep -q '"needs": "tab.show"' "$C/stats.schema.json" || fail "tab settings don't grey out under Stats in tab"
# in a Bed Wars game: the new columns, the guild from one guild lookup
flag location "mini4D BEDWARS - BEDWARS_EIGHT_TWO Lighthouse"
wait_for "$L" "location .*mini4D"
for _ in $(seq 1 50); do tabkey; tabframe | grep -q "GAME TEXT §7\[TST\] at" && break; sleep 0.2; done
F=$(tabframe)
echo "$F" | grep -q "GAME TEXT §7\[TST\] at" || fail "no Guild cell: $F"
echo "$F" | grep -q "GAME TEXT §7NWL at" || fail "no Network level heading: $F"
# SkyWars: its own columns
flag location "mini5E SKYWARS - solo_normal Aegis"
wait_for "$L" "location .*mini5E"
for _ in $(seq 1 50); do tabkey; tabframe | grep -q "GAME TEXT §7KDR at" && break; sleep 0.2; done
F=$(tabframe)
echo "$F" | grep -q "GAME TEXT §7KDR at" || fail "no SkyWars columns: $F"
echo "$F" | grep -q "GAME TEXT §7\[1⋆\] at" || fail "no SkyWars level cell: $F"
# other games: a few fixed columns each, nested stats too (Pit)
flag location "mini5F WALLS3 - standard Dragonkeep"
wait_for "$L" "location .*mini5F"
for _ in $(seq 1 50); do tabkey; tabframe | grep -q "GAME TEXT §.2.00 at" && break; sleep 0.2; done
F=$(tabframe)
echo "$F" | grep -q "GAME TEXT §7FKDR at" || fail "no Mega Walls columns: $F"
echo "$F" | grep -q "GAME TEXT §.2.00 at" || fail "no Mega Walls FKDR cell: $F"
flag location "pit2 PIT - PIT The_Pit"
wait_for "$L" "location .*pit2"
for _ in $(seq 1 50); do tabkey; tabframe | grep -q "GAME TEXT §.III at" && break; sleep 0.2; done
F=$(tabframe)
echo "$F" | grep -q "GAME TEXT §7Prestige at" || fail "no Pit columns: $F"
echo "$F" | grep -q "GAME TEXT §.III at" || fail "no Pit prestige from the nested stats: $F"
echo "$F" | grep -q "GAME TEXT §.3.00 at" || fail "no Pit KDR from the nested stats: $F"
flag location "lobby6 SKYWARS lobby6 LOBBY -"
wait_for "$L" "location .*lobby6"
grep -q "menu drawing failed" "$L" && fail "menu errors in the log"
echo "ok  tab editor: drag, take out, add (Guild asks first), folded Duels/SkyWars; guild and level cells; SkyWars columns; Mega Walls and Pit columns"

# monthly columns: the last 30 days from Aurora (10 players per request), else Urchin (one per player); a hint with no key
grep -q '"Monthly FKDR"' "$C/stats.schema.json" || fail "no monthly columns offered"
grep -q 'Monthly stats need an Aurora or Urchin key' "$C/stats.schema.json" || fail "monthly columns don't ask first"
say "/prism set stats tab.columns Monthly FKDR, Monthly finals, Stars"
wait_for "$C/stats.json" '"tab.columns": \["Monthly FKDR", "Monthly finals", "Stars"\]'
flag location "mini4F BEDWARS - BEDWARS_EIGHT_TWO Lighthouse"
wait_for "$L" "location .*mini4F"
wait_for "$O" "Add an Aurora or Urchin key in Sources and keys to see monthly stats"
printf '{"keys": {"hypixel": "plain:%s", "urchin": "plain:%s"}}\n' "$(printf hypkey | base64)" "$(printf urkey | base64)" > "$C/prism.sources.json"
for _ in $(seq 1 50); do tabkey; tabframe | grep -q "GAME TEXT §f2.50 at" && break; sleep 0.2; done
F=$(tabframe)
echo "$F" | grep -q "GAME TEXT §7MFKDR at" || fail "no monthly FKDR heading: $F"
echo "$F" | grep -q "GAME TEXT §f2.50 at" || fail "no monthly FKDR from Urchin (50 / 20): $F"
grep -q "^/v3/player/sessions/custom?duration=30d&player=000000000000400080000000000000fd" "$W/api-posts" || fail "Urchin not asked for 30 days"
# with an Aurora key too, Aurora is asked instead
printf '{"keys": {"hypixel": "plain:%s", "urchin": "plain:%s", "aurora": "plain:%s"}}\n' "$(printf hypkey | base64)" "$(printf urkey | base64)" "$(printf aurkey | base64)" > "$C/prism.sources.json"
for _ in $(seq 1 50); do tabkey; tabframe | grep -q "GAME TEXT §612.00 at" && break; sleep 0.2; done
F=$(tabframe)
echo "$F" | grep -q "GAME TEXT §612.00 at" || fail "no monthly FKDR from Aurora (120 / 10): $F"
echo "$F" | grep -q "GAME TEXT §a120 at" || fail "no monthly finals cell: $F"
N=$(grep -c "^/v4/sessions/custom" "$W/api-posts")
[ "$N" -le 2 ] || fail "Aurora asked $N times for one lobby"
tr -d ' \n' < "$W/api-posts" | grep -q '/v4/sessions/custom?key=aurkey{"uuids":\[[^]]*0fd"' || fail "Aurora not asked in a batch"
# "This month": from the 1st at midnight (your time zone)
say "/prism set stats monthly.period This month"
FROM="$(date -d "$(date +%Y-%m-01) 00:00" +%s)000"
for _ in $(seq 1 50); do tabkey; grep -q "\"from\": *$FROM" "$W/api-posts" && break; sleep 0.2; done
grep -q "\"from\": *$FROM" "$W/api-posts" || fail "This month didn't ask Aurora from the 1st ($FROM)"
grep -q "aurkey\|urkey" "$L" && fail "a monthly key reached the log"
# /player shows the other tab columns you picked: a monthly row, and guild/level on a line
say "/prism set stats monthly.period Last 30 days" "/prism set stats tab.columns Guild, Network level, Monthly FKDR, Stars"
wait_for "$C/stats.json" '"tab.columns": \["Guild", "Network level", "Monthly FKDR", "Stars"\]'
say "/player k3j9x0q2m1"
screen_is prism.core.menu.PrismScreen
panel_has "| §7Guild §.Testers \[TST\]  §8·  §7NWL "
panel_has "| §bLast 30 days | §612.00 | "
flag key 1
screen_is null
say "/prism set stats tab.columns Stars, FKDR, WLR, Finals, Wins"
flag location "lobby7 BEDWARS lobby7 LOBBY -"
wait_for "$L" "location .*lobby7"
echo "ok  monthly columns: Aurora in batches, Urchin one by one, this month or 30 days, a hint with no key, keys kept out of the log"

# replays: no stats in tab unless In replays is on; then the replay's players are found by name (version 2 UUIDs there,
# names ending in §r), and the people watching ([Viewer]) get none
touch "$W/replay"
flag location "replay1 REPLAY - - -"
wait_for "$L" "location .*replay1"
for _ in $(seq 1 30); do tabkey; tabframe | grep -q "GAME TEXT §7Lvl at" || break; sleep 0.2; done
tabframe | grep -q "GAME TEXT §7Lvl at" && fail "stats in a replay with In replays off: $(tabframe)"
flag team "k3j9x0q2m1 Viewers §7[Viewer] "   # you, watching: not in the game, no stats
flag tabadd "00000000-0000-2000-8000-0000000000c1 Replayer§r -"   # how Hypixel's replays name their players
say "/prism set stats tab.replays true"
for _ in $(seq 1 50); do tabkey; tabframe | grep -q "GAME TEXT §f777 at" && break; sleep 0.2; done
F=$(tabframe)
echo "$F" | grep -q "GAME TEXT §7Lvl at" || fail "no Stats columns in a replay with In replays on: $F"
echo "$F" | grep -q "GAME TEXT §f777 at" || fail "a replay player wasn't found by name: $F"
echo "$F" | grep -q "GAME TEXT §.3.00 at\|GAME TEXT §.300 at" && fail "a replay's viewer got stats: $F"
say "/prism set stats tab.replays false"
rm -f "$W/replay"
flag team "k3j9x0q2m1 - -"
flag tabremove "00000000-0000-2000-8000-0000000000c1"
flag location "lobby8 BEDWARS lobby8 LOBBY -"
wait_for "$L" "location .*lobby8"
echo "ok  replays: stats in tab only with In replays on, players found by name"

# built-in Nicks: nicks (version 1 UUIDs) labelled in tab and above names; named by skin, the Denicker API and numbers (Aurora)
grep -q "enabled Nicks " "$L" || fail "built-in Nicks not enabled"
printf '{"keys": {"hypixel": "plain:%s", "denicker": "plain:%s", "aurora": "plain:%s"}}\n' "$(printf hypkey | base64)" "$(printf denkey | base64)" "$(printf aurkey | base64)" > "$C/prism.sources.json"
sleep 1
skin() { printf '{"profileName":"%s","textures":{"SKIN":{"url":"http://textures.minecraft.net/texture/%s"}}}' "$1" "$2" | base64 -w0; }
NICKSKIN=$(head -1 "$ROOT/java/builtins/nicks/src/main/resources/nick-skins.txt")
say "/prism set nicks sources.submit true"
flag tabadd "$(printf '%s\n' "00000000-0000-1000-8000-0000000000a1 SkinNick $(skin RealGuy 0a1b2c3d4e5f)" \
    "00000000-0000-1000-8000-0000000000a2 DbNick $(skin SomeoneElse "$NICKSKIN")" "00000000-0000-1000-8000-0000000000a3 NumNick -")"
wait_for "$O" "${TAG}§.SkinNick §7is §fRealGuy §8(skin)"
wait_for "$O" "${TAG}§.DbNick §7is §fDbGuy §8(Denicker)"
for _ in $(seq 1 30); do tabkey; tabframe | grep -q "§c(DbGuy)" && break; sleep 0.2; done
F=$(tabframe)
echo "$F" | grep -q "GAME TEXT SkinNick§r §c(RealGuy) at" || fail "no skin name in tab: $F"
echo "$F" | grep -q "GAME TEXT DbNick§r §c(DbGuy) at" || fail "no Denicker name in tab: $F"
echo "$F" | grep -q "GAME TEXT NumNick§r §c\[NICK\] at" || fail "no [NICK] in tab: $F"
for _ in $(seq 1 60); do grep -q "card shown: NumNick \[Nick is nicked\]" "$L" && break; sleep 0.3; done
grep -q "card shown: NumNick \[Nick is nicked\]" "$L" || fail "no alert for a nick nobody named"
# numbers: a final and a bed line; only NumGuy is in both (Far is too far off)
flag system "Tester was NumNick's final #4,210. FINAL KILL!"
sleep 1
grep -q "NumGuy" "$O" && fail "named from one number"
flag system "BED DESTRUCTION > Red Bed was bed #812 destroyed by NumNick!"
for _ in $(seq 1 30); do tabkey; tabframe | grep -q "§c(NumGuy)" && break; sleep 0.2; done
tabframe | grep -q "GAME TEXT NumNick§r §c(NumGuy) at" || fail "numbers didn't name NumNick"
wait_for "$O" "${TAG}§.NumNick §7is §fNumGuy §8(numbers)"
wait_for "$W/api-posts" "/add?nick=SkinNick&username=RealGuy&uuid=00000000000040008000000000000007&source=Prism+%28skin%29"
wait_for "$W/api-posts" "/add?nick=NumNick&username=NumGuy&uuid=00000000000040008000000000000006&source=Prism+%28numbers%29"
grep -q "/add?.*DbNick" "$W/api-posts" && fail "a name Denicker gave was sent back to it"
flag labels 1
for _ in $(seq 1 30); do grep -q "GAME LABEL §c(RealGuy)" "$O" && break; sleep 0.2; done
grep -q "GAME LABEL §c(RealGuy)" "$O" || fail "no label above a nick's name"
# Bedlify, TrickAPI and a source you added: the newest record any of them has names the nick
printf '{"keys": {"hypixel": "plain:%s", "denicker": "plain:%s", "aurora": "plain:%s", "bedlify": "plain:%s", "tricklist": "plain:%s"}}\n' "$(printf hypkey | base64)" "$(printf denkey | base64)" "$(printf aurkey | base64)" "$(printf bedkey | base64)" "$(printf trickkey | base64)" > "$C/prism.sources.json"
say "/prism set nicks alerts.named-card false"   # no cards to hold up the ones later tests wait for
sleep 1
flag tabadd "00000000-0000-1000-8000-0000000000b1 BothNick -"
wait_for "$O" "${TAG}§.BothNick §7is §fNewGuy §8(TrickAPI)"
# TrickAPI takes one request per 10 s: one nick waits its turn, another is asked again after it
flag tabadd "$(printf '%s\n' "00000000-0000-1000-8000-0000000000b2 TrickNick -" "00000000-0000-1000-8000-0000000000b3 BedNick -")"
for _ in $(seq 1 200); do grep -q "BedNick §7is §fBedGuy" "$O" && break; sleep 0.1; done
grep -q "${TAG}§.BedNick §7is §fBedGuy §8(Bedlify)" "$O" || fail "Bedlify didn't name BedNick"
for _ in $(seq 1 350); do grep -q "TrickNick §7is §fTrickReal" "$O" && break; sleep 0.1; done
grep -q "${TAG}§.TrickNick §7is §fTrickReal §8(TrickAPI)" "$O" || fail "TrickAPI didn't name TrickNick"
grep -q "BothNick §7is §fOldGuy" "$O" && fail "an older record named BothNick"
say "/prism menu"
screen_is prism.core.menu.PrismScreen
click_on "page:nicks"
seek "nicks/sources:fold"
click_on "nicks/sources:fold"
seek "nicks/sources.custom"
click_on "nicks/sources.custom"
flag chars "https://example.com/nothing"
flag key 28
for _ in $(seq 1 30); do grep -q "needs {nick}" "$L" "$C/nicks.json" 2>/dev/null && break; sleep 0.1; done
grep -q "example.com" "$C/nicks.json" && fail "a URL without {nick} was added"
click_on "nicks/sources.custom"
flag chars "http://127.0.0.1:$APIPORT/mine/{nick}"
flag key 28
wait_for "$C/nicks.json" "/mine/{nick}"
wait_for "$C/nicks.schema.json" '"removes": "sources.custom"'
MINE=$(python3 -c 'import json,sys; print([s["source"] for sec in json.load(open(sys.argv[1]))["sections"] for s in sec["settings"] if s.get("removes")][0])' "$C/nicks.schema.json")
wait_for "$C/prism.sources.state.json" "\"id\": \"$MINE\""
flag tabadd "00000000-0000-1000-8000-0000000000b4 CustomNick -"
wait_for "$O" "${TAG}§.CustomNick §7is §fCustomGuy §8(127.0.0.1)"
seek "nicks/sources.source-$MINE.remove"
click_on "nicks/sources.source-$MINE.remove"
for _ in $(seq 1 30); do grep -q '"removes"' "$C/nicks.schema.json" || break; sleep 0.1; done
grep -q '"removes"' "$C/nicks.schema.json" && fail "Remove didn't take out your source"
# values are saved a moment after the change (the schema right away)
for _ in $(seq 1 30); do grep -q "/mine/" "$C/nicks.json" || break; sleep 0.1; done
grep -q "/mine/" "$C/nicks.json" && fail "the URL is still saved after Remove"
flag key 1
screen_is null
say "/prism set nicks alerts.named-card true"
flag tabremove "$(printf '%s\n' 00000000-0000-1000-8000-0000000000b1 00000000-0000-1000-8000-0000000000b2 00000000-0000-1000-8000-0000000000b3 00000000-0000-1000-8000-0000000000b4)"
# block list: kept from Blocked/Unblocked lines and a hidden /block list (all pages); a blocked nick's new name names them
sent() { grep -c "SERVER GOT C01PacketChatMessage $1\$" "$O" || true; }
wait_sent() { local n; n=$(sent "$1"); flag location "$2"; for _ in $(seq 1 100); do [ "$(sent "$1")" -gt "$n" ] && return 0; sleep 0.1; done; fail "no hidden '$1'"; }
flag tabadd "$(printf '%s\n' "00000000-0000-1000-8000-0000000000a4 BlockNick -" "00000000-0000-1000-8000-0000000000a5 SevOne -" "00000000-0000-1000-8000-0000000000a6 SevTwo -")"
for _ in $(seq 1 60); do grep -q "card shown: SevTwo \[Nick is nicked\]" "$L" && break; sleep 0.3; done
flag system "Blocked BlockNick."
sleep 2
wait_sent "/block list" "lobby9 BEDWARS lobby9 LOBBY -"
N2=$(sent "/block list 2")
flag system "$(printf '%s\n' "-----------------" "Blocked Players (Page 1 of 2)" "1. Friend" "2. BlockNick")"
for _ in $(seq 1 50); do [ "$(sent "/block list 2")" -gt "$N2" ] && break; sleep 0.1; done
[ "$(sent "/block list 2")" -gt "$N2" ] || fail "didn't ask for the block list's page 2"
flag system "$(printf '%s\n' "Blocked Players (Page 2 of 2)" "3. Pal" "-----------------")"
sleep 1.5
grep "GAME CHAT" "$O" | grep -q "Blocked Players\|1\. Friend\|3\. Pal" && fail "the hidden block list showed in chat"
grep "GAME CHAT" "$O" | grep -q "Blocked BlockNick\." || fail "a Blocked line was hidden"
flag system "$(printf '%s\n' "Blocked SevOne." "Blocked SevTwo.")"
sleep 2
wait_sent "/block list" "lobby10 BEDWARS lobby10 LOBBY -"
flag system "$(printf '%s\n' "Blocked Players (Page 1 of 1)" "1. Friend" "2. RealBlock" "3. Pal" "4. SevOne" "5. SevTwo")"
wait_for "$O" "${TAG}§.BlockNick §7is §fRealBlock §8(block list)"
sleep 2
wait_sent "/block list" "lobby11 BEDWARS lobby11 LOBBY -"
flag system "$(printf '%s\n' "Blocked Players (Page 1 of 1)" "1. Friend" "2. RealBlock" "3. Pal" "4. Ann" "5. Bob")"
wait_for "$O" "${TAG}§.SevOne§7, §.SevTwo §7are §fAnn§7, §fBob §8(block list, can't tell which)"
grep "GAME CHAT" "$O" | grep -q "Blocked Players" && fail "the hidden block list showed in chat"
# auto block: in a game, an unnamed nick on another team is blocked (never a teammate); named, it's unblocked
say "/prism set nicks general.blocks false" "/prism set nicks general.autoBlock true"   # works without Block list
flag team "$(printf '%s\n' "AutoNick Blue §9§lB §9" "MateNick Red §c§lR §c")"
flag location "mini20 BEDWARS - BEDWARS_FOUR_FOUR Lighthouse"
flag tabadd "$(printf '%s\n' "00000000-0000-1000-8000-0000000000a7 AutoNick -" "00000000-0000-1000-8000-0000000000a8 MateNick -")"
# a nick is blocked once every list has answered: TrickAPI's turn can be 10.5 s away, plus its 6 s to answer
for _ in $(seq 1 250); do [ "$(sent "/block add AutoNick")" -gt 0 ] && break; sleep 0.1; done
[ "$(sent "/block add AutoNick")" -gt 0 ] || fail "an unnamed nick on another team wasn't auto-blocked"
flag system "Blocked AutoNick."
sleep 1.5
[ "$(sent "/block add MateNick")" -gt 0 ] && fail "a teammate was auto-blocked"
grep "GAME CHAT" "$O" | grep -q "Blocked AutoNick\." && fail "the auto block's Blocked line showed in chat"
say "/prism set nicks general.blocks true"   # Block list reads the list: the rename names it
wait_sent "/block list" "mini21 BEDWARS - BEDWARS_FOUR_FOUR Lighthouse"
flag system "$(printf '%s\n' "Blocked Players (Page 1 of 1)" "1. Friend" "2. RealBlock" "3. Pal" "4. Ann" "5. Bob" "6. RealAuto")"
wait_for "$O" "${TAG}§.AutoNick §7is §fRealAuto §8(block list)"
for _ in $(seq 1 50); do [ "$(sent "/block remove RealAuto")" -gt 0 ] && break; sleep 0.1; done
[ "$(sent "/block remove RealAuto")" -gt 0 ] || fail "a named auto-blocked nick wasn't unblocked"
flag system "Unblocked RealAuto."
sleep 1
grep "GAME CHAT" "$O" | grep -q "Unblocked RealAuto\." && fail "the auto unblock's line showed in chat"
# an auto block says so in chat with an Unblock button (/unblock): Hypixel's lines hidden, even wrapped in dividers
grep -q "${TAG}§7Auto-blocked §.AutoNick §a\[Unblock\] HOVER{§7Blocked until this nick is named.* BUTTON{§a\[Unblock\]|§7Click to unblock §fAutoNick|RUN_COMMAND /unblock AutoNick}" "$O" || fail "no Auto-blocked line with an Unblock button"
flag team "UndoNick Blue §9§lB §9"
flag tabadd "00000000-0000-1000-8000-0000000000a9 UndoNick -"
for _ in $(seq 1 250); do [ "$(sent "/block add UndoNick")" -gt 0 ] && break; sleep 0.1; done   # lists first, as above
[ "$(sent "/block add UndoNick")" -gt 0 ] || fail "UndoNick wasn't auto-blocked"
flag system "$(printf '%s\n' "-----------------------------" "Blocked UndoNick." "-----------------------------")"
wait_for "$O" "${TAG}§7Auto-blocked §.UndoNick"
say "/unblock UndoNick"
for _ in $(seq 1 50); do [ "$(sent "/block remove UndoNick")" -gt 0 ] && break; sleep 0.1; done
[ "$(sent "/block remove UndoNick")" -gt 0 ] || fail "/unblock didn't unblock"
flag system "Unblocked UndoNick."
wait_for "$O" "${TAG}§7Unblocked §.UndoNick"
sleep 0.5
grep "GAME CHAT" "$O" | grep -q "Blocked UndoNick\.\|Unblocked UndoNick\." && fail "Hypixel's block lines showed for an auto block or /unblock"
grep -q '"key": "general.autoBlock"' "$C/nicks.schema.json" || fail "no Auto block setting in the schema"
say "/prism set nicks general.autoBlock false"
flag location "lobby12 BEDWARS lobby12 LOBBY -"
grep -q "denkey\|aurkey" "$L" && fail "a key reached the log"
grep -q '"key": "general.skins"' "$C/nicks.schema.json" || fail "no Nicks settings in the schema"
echo "ok  nicks: [NICK] and real names in tab and above names, from skins, the Denicker API, kill/bed numbers, the block list and auto block"

# built-in Blacklist Tags: real players in a game looked up on each blacklist (Urchin, Aurora, Tricklist, Xadia); icons, red names, alerts, /tag
grep -q "enabled Blacklist Tags " "$L" || fail "built-in Blacklist Tags not enabled"
printf '{"keys": {"hypixel": "plain:%s", "denicker": "plain:%s", "aurora": "plain:%s", "urchin": "plain:%s", "tricklist": "plain:%s", "xadia": "plain:%s", "zumo": "plain:%s", "aubrey": "plain:%s", "winstreak": "plain:%s", "caramel": "plain:%s"}}\n' \
    "$(printf hypkey | base64)" "$(printf denkey | base64)" "$(printf aurkey | base64)" "$(printf urkey | base64)" "$(printf trickkey | base64)" "$(printf xadkey | base64)" \
    "$(printf zumokey | base64)" "$(printf aubkey | base64)" "$(printf wskey | base64)" "$(printf carkey | base64)" > "$C/prism.sources.json"
sleep 1
TB=00000000-0000-4000-8000-000000000
flag tabadd "$(printf '%s\n' "${TB}0b1 TagGuy -" "${TB}0b2 RiskGuy -" "${TB}0b3 TrickGuy -" "${TB}0b4 XadGuy -" "${TB}0b5 CleanGuy -" "${TB}0b6 DcGuy -" "${TB}0b7 ZumoGuy -" "${TB}0b8 AubGuy -" "${TB}0b9 WsGuy -" "${TB}0ba CarGuy -")"
flag location "mini6F BEDWARS - BEDWARS_EIGHT_ONE Lighthouse"
wait_for "$L" "location .*mini6F"
# a row's shade: the GAME RECT at the same height as the name's text
shade() { local y; y=$(echo "$F" | grep "GAME TEXT $1" | head -1 | sed 's/.*,//'); [ -n "$y" ] && echo "$F" | grep -q "GAME RECT $2 at [0-9]*,$y\$"; }
# a name's icon in tab: a GAME ICON in the colour (a regex) in the name's row (its ping line says where that starts and how wide it is)
icon() { echo "$F" | awk -v c="^$2\$" -v n="$1" '
  $2=="TAB" && $3=="ping" && $4==n {split($6, r, ","); w=$8}
  $2=="ICON" && $3~c {at[++k]=$5}
  END{for (i=1; i<=k; i++) {split(at[i], a, ","); if (w && a[2]==r[2] && a[1]+0>r[1]+0 && a[1]+0<r[1]+w) f=1} exit !f}'; }
for _ in $(seq 1 60); do tabkey; F=$(tabframe); icon XadGuy 8899aa && shade CleanGuy 70ff8a1f && icon TrickGuy 9d4444 && icon CarGuy ff5555 && icon WsGuy ff0000 && break; sleep 0.3; done
F=$(tabframe)
icon TagGuy ff0000 || fail "Urchin's Sniper tag didn't show (red icon): $F"
shade TagGuy 90b34700 || fail "a Sniper's row isn't dark orange: $F"
icon RiskGuy ffff55 || fail "Aurora's tag didn't show (yellow icon): $F"
shade RiskGuy 70ff8a1f || fail "Aurora's tag + stats didn't make an orange row: $F"
icon TrickGuy 9d4444 || fail "Tricklist's tag didn't show: $F"
icon XadGuy 8899aa || fail "Xadia's tag didn't show: $F"
icon ZumoGuy ff0000 || fail "Zumo's tag didn't show: $F"
icon AubGuy ffa500 || fail "Aubrey's tag didn't show: $F"
icon WsGuy ff0000 || fail "Winstreak's tag didn't show (legit + sniper): $F"
icon CarGuy ff5555 || fail "Caramel's tag didn't show (or Verified did): $F"
grep -q "zumokey\|aubkey\|wskey\|carkey" "$L" && fail "a blacklist key reached the log"
echo "$F" | grep -q "GAME TEXT CleanGuy at" && ! icon CleanGuy "[0-9a-f]*" || fail "an untagged player got icons, or their name changed: $F"
shade CleanGuy 70ff8a1f || fail "disconnects didn't make an orange row: $F"
echo "$F" | grep -q "GAME TEXT §.TagGuy" && fail "a name was recoloured: $F"
wait_for "$O" "${TAG}§.TagGuy §7is §cSniper §8(Urchin).*HOVER{§.TagGuy|.*|§cSniper §8(Urchin)|§7Queues"
wait_card "TagGuy \[Tagged is"
wait_for "$O" "SERVER GOT C01PacketChatMessage /pc TagGuy is tagged: Sniper (Urchin)$"
tr -d ' \n' < "$W/api-posts" | grep -q "/v3/players{[^}]*0000000000a" && fail "a nick was looked up"
# a nick Nicks named (SkinNick is RealGuy): the real player's tags are asked for and their stats show on the nick's row
tr -d ' \n' < "$W/api-posts" | grep -q "/v3/players{[^}]*00000000000040008000000000000007" || fail "a named nick's real account wasn't looked up for tags"
for _ in $(seq 1 30); do tabkey; tabframe | grep -q "GAME TEXT §f777 at" && break; sleep 0.3; done
tabframe | grep -q "GAME TEXT §f777 at" || fail "a named nick's row didn't get the real player's stats: $(tabframe)"
grep -q "/v3/player/blacklist" "$W/api-posts" || fail "Aurora not asked"
# the game starts: risky players' disconnect share in one line, the numbers on hover
flag system "§eProtect your bed and destroy the enemy beds."
wait_for "$O" "${TAG}§7Disconnects §8» §7.*§.CleanGuy §e30% §8(+61).*HOVER{§dDisconnects|.*§.CleanGuy§7: §e30 §7of §f100 §7final deaths §8(+61 score)"
grep "§7Disconnects §8» " "$O" | grep -q "§.TagGuy §8?" || fail "a risky player without stats was left out of the disconnects line"
grep "§7Disconnects §8» " "$O" | grep -q "§.DcGuy §e22% §8(+28)" || fail "a player leaving 22% of games wasn't in the disconnects line"
grep "§7Disconnects §8» " "$O" | grep -q "k3j9x0q2m1\|Alice" && fail "a normal player was in the disconnects line"
say "/prism set tags general.verified true"   # Tricklist's tag isn't confirmed
for _ in $(seq 1 30); do tabkey; F=$(tabframe); icon TrickGuy 9d4444 || break; sleep 0.2; done
icon TrickGuy 9d4444 && fail "an unconfirmed tag showed with Checked tags only"
say "/prism set tags general.verified false"
say "/prism set tags general.icons false"
wait_for "$C/tags.json" '"general.icons": false'
say "/prism menu"
screen_is prism.core.menu.PrismScreen
click_on "page:tags"
click_on "tags/reset"   # asks first
click_on "tags/reset"
wait_for "$C/tags.json" '"general.icons": true'
grep -q "urchin" "$C/prism.sources.json" || fail "reset took a key away"
flag key 1
screen_is null
say "/score CleanGuy"   # where the points come from
wait_for "$O" "${TAG}§7§.CleanGuy §8» §7§.[0-9]* §7points"
grep -q "§8- §fDisconnects 30% §7" "$O" || fail "/score didn't list the disconnects"
say "/score TagGuy"
wait_for "$O" "§8- §cSniper §7150 §8(Urchin)"
say "/tag TagGuy queue sniping"
wait_for "$O" "Tagged §.TagGuy §7as a §cSniper §8(Urchin)"
tr -d ' \n' < "$W/api-posts" | grep -q '/v3/tags?uuid=000000000000400080000000000000b1{"type":"sniper","reason":"queuesniping"}' || fail "/tag sent the wrong thing: $(cat "$W/api-posts")"
say "/tag SkinNick he snipes"
wait_for "$O" "SkinNick isn't in your recent games, or is a nick"
say "/tag NeverSeen he snipes"
wait_for "$O" "NeverSeen isn't in your recent games, or is a nick"
grep -q '"key": "sources.source-urchin"' "$C/tags.schema.json" || fail "no Urchin key box in Blacklist Tags"
grep -q '"source": "aurora"' "$C/nicks.schema.json" || fail "no Aurora key box in Nicks"
grep -q "urkey\|trickkey\|xadkey" "$L" && fail "a key reached the log"
# a new server: tagged players' tags are saved (2 hours), untagged players are asked again in the next game
flag tabremove "$(printf '%s\n' "${TB}0b7" "${TB}0b8" "${TB}0b9" "${TB}0ba")"   # fewer tag cards for the sections after
sleep 1.5   # TagGuy, asked again after /tag, answered
say "/tag zumoguy left early"   # gone from tab, still this game
wait_for "$O" "Tagged §.zumoguy §7as a §cSniper §8(Urchin)"
tr -d ' \n' < "$W/api-posts" | grep -q '/v3/tags?uuid=000000000000400080000000000000b7{"type":"sniper","reason":"leftearly"}' || fail "/tag on a player who left sent the wrong thing: $(cat "$W/api-posts")"
: > "$W/api-posts"
flag location "mini6G BEDWARS - BEDWARS_EIGHT_ONE Lighthouse"
wait_for "$L" "location .*mini6G"
say "/tag AubGuy last game"   # left in the game before this one
wait_for "$O" "Tagged §.AubGuy §7as a §cSniper §8(Urchin)"
TCJ=""; for _ in $(seq 1 30); do TCJ=$(find "$W/home" -name tags-cache.json 2>/dev/null | head -1); [ -n "$TCJ" ] && break; sleep 0.2; done
[ -n "$TCJ" ] || fail "tags weren't saved at a new server"
grep -q "00000000-0000-4000-8000-0000000000b1" "$TCJ" || fail "a tagged player's tags weren't saved: $(cat "$TCJ")"
grep -q "0000000000b5" "$TCJ" && fail "an untagged player was saved"
for _ in $(seq 1 30); do tr -d ' \n' < "$W/api-posts" | grep -q "/v3/players{[^}]*0000000000b5" && break; sleep 0.3; done
tr -d ' \n' < "$W/api-posts" | grep -q "/v3/players{[^}]*0000000000b5" || fail "an untagged player wasn't asked again in the next game: $(cat "$W/api-posts")"
tr -d ' \n' < "$W/api-posts" | grep -q "/v3/players{[^}]*0000000000b1" && fail "a tagged player was asked again within 2 hours"
echo "ok  blacklist tags: Urchin, Aurora, Tricklist, Xadia, Zumo, Aubrey, Winstreak, Caramel icons, orange rows from tags and stats, alerts, disconnects at game start, checked only, /tag, key boxes, tags kept for tagged players only"

# built-in Pregame: parties joining a Bed Wars pregame (join lines close together), leaves, Auto Dodge with retries
grep -q "enabled Pregame " "$L" || fail "built-in Pregame not enabled"
flag location "mini7B BEDWARS - BEDWARS_FOUR_FOUR Lighthouse"
wait_for "$L" "location .*mini7B"
flag system "Tester has joined (5/16)!"
sleep 2.5   # (your own join line waits up to 2s for the Mod API's party answer)
flag system "$(printf '%s\n' "Pa1 has joined (6/16)!" "Pa2 has joined (7/16)!" "Pa3 has joined (8/16)!")"
wait_for "$O" "${TAG}§7Party of §e3 §7joined §8(8/16)"
sleep 0.5
flag system "Solo1 has joined (9/16)!"
sleep 0.5
grep -q "Party of §e1\|Your party of" "$O" && fail "a solo or your own join line was called a party"
flag system "$(printf '%s\n' "Pa1 has quit!" "Pa2 has quit!")"
wait_for "$O" "Party of §e2 §7left §8(7/16)"
grep -q "SERVER GOT C01PacketChatMessage /l$" "$O" && fail "dodged with Auto Dodge's triggers off"
say "/prism set lobby dodge.on true" "/prism set lobby dodge.parties true" "/prism set lobby dodge.partysize 2+"
sleep 0.5
flag system "$(printf '%s\n' "Pb1 has joined (8/16)!" "Pb2 has joined (9/16)!")"
wait_for "$O" "§cDodging §8» §7Party of §e2 §7joined §8(9/16)"
wait_for "$O" "SERVER GOT C01PacketChatMessage /l$"
wait_for "$O" "Dodge didn't go through, trying again §8(2/3)"   # no world change within 2s
flag location "mini7C BEDWARS - BEDWARS_FOUR_FOUR Lighthouse"   # the dodge went through
wait_for "$L" "location .*mini7C"
sleep 3.5
[ "$(grep -c "SERVER GOT C01PacketChatMessage /l$" "$O")" = 2 ] || fail "kept dodging after the world changed"
# pregame names in tab and the world are "§k" + the join line's name: that's no nick
flag tabadd "00000000-0000-2000-8000-0000000000c1 §kQz9 -"
sleep 0.2
flag system "Qz9 has joined (3/16)!"
sleep 0.8
grep -q "A §enick §7joined" "$O" && fail "a pregame player (§k name in tab) was called a nick"
# open queue: your own join line comes right after the new location, before its event
say "/prism set lobby dodge.open true"
sleep 0.3
flag location "mini7D BEDWARS - BEDWARS_FOUR_FOUR Lighthouse"
flag system "Tester has joined (9/16)!"
wait_for "$O" "§cDodging §8» §7§e[0-9]*+* §7already in the lobby §8(9/16)"
flag location "mini7E BEDWARS - BEDWARS_FOUR_FOUR Lighthouse"
wait_for "$L" "location .*mini7E"
# nicks: someone who shows up under a name no join line had is a nick; never your party, whose join lines aren't scrambled (a nicked teammate)
say "/prism set lobby dodge.open false" "/prism set lobby dodge.parties false" "/prism set lobby dodge.nicks true" "/prism set lobby dodge.nickcount 1+"
sleep 0.3
flag location "mini7F BEDWARS - BEDWARS_FOUR_THREE Lighthouse"
wait_for "$L" "location .*mini7F"
flag system "Tester has joined (1/12)!"
sleep 2.5
flag tabadd "00000000-0000-2000-8000-0000000000d1 MateNicked -"   # your nicked teammate shows up; their join line has a name of its own, unscrambled
sleep 0.05
flag system "Mn4 has joined (2/12)!"
sleep 1
grep -q "A §enick §7joined" "$O" && fail "your own nicked teammate was called a nick (or dodged)"
flag tabadd "00000000-0000-2000-8000-0000000000d2 §kWw1 -"
sleep 0.05
flag system "§kYy2§r§e has joined (3/12)!"
wait_for "$O" "§cDodging §8» .*A §enick §7joined"
flag location "mini7G BEDWARS - BEDWARS_FOUR_THREE Lighthouse"
wait_for "$L" "location .*mini7G"
flag tabremove "$(printf '%s\n' 00000000-0000-2000-8000-0000000000d1 00000000-0000-2000-8000-0000000000d2)"
# tagged players: whoever talks in pregame is looked up on the blacklists, their tags go in the stats line, and Tagged players dodges
flag tabremove "$(printf '%s\n' "${TB}0b1" "${TB}0b2" "${TB}0b3" "${TB}0b4" "${TB}0b5" "${TB}0b6")"   # in pregame nobody's real account is in tab: TagGuy only talks
say "/prism set lobby dodge.nicks false" "/prism set lobby dodge.tagged true"
sleep 0.3
flag location "mini7H BEDWARS - BEDWARS_FOUR_THREE Lighthouse"
wait_for "$L" "location .*mini7H"
hear "[MVP+] TagGuy: hi"
wait_for "$O" "§.TagGuy §8- .*§8- §cSniper §8(Urchin).*HOVER{§cSniper §8(Urchin)|§7Queues"
wait_for "$O" "§cDodging §8» §7§.TagGuy §7is tagged §cSniper"
flag location "mini7I BEDWARS - BEDWARS_FOUR_THREE Lighthouse"
wait_for "$L" "location .*mini7I"
# Tricklist's own name for a booster; its answer can come after Pregame stopped waiting (TrickAPI's turns), so it counts in the next lobby
hear "[MVP+] BoostGuy: hi"
for _ in $(seq 1 350); do grep -q "0000000000bb" "$W/trick" 2>/dev/null && break; sleep 0.1; done
grep -q "0000000000bb" "$W/trick" || fail "Tricklist wasn't asked about a pregame talker"
sleep 1
flag location "mini7K BEDWARS - BEDWARS_FOUR_THREE Lighthouse"
wait_for "$L" "location .*mini7K"
sleep 1
hear "[MVP+] BoostGuy: hi"
wait_for "$O" "§cDodging §8» §7§.BoostGuy §7is tagged §cBoosted"
say "/prism set lobby dodge.tagged false" "/prism set lobby dodge.nicks false"
# Sniper finder: a listed sniper and a tagged cheater left a lobby for your mode and map; a failed check is tried again
say "/prism set lobby snipers.on true"
sleep 2.5   # the shared list
flag location "mini7J BEDWARS - BEDWARS_FOUR_THREE Lectus"
wait_for "$L" "location .*mini7J"
touch "$W/lobbies"
wait_for "$O" "${TAG}.*LobSnipe.* is likely in your game .*(Threes · Lectus)"
for _ in $(seq 1 600); do grep -q "LobCheat.* (Closet Cheater) is likely in your game" "$O" && break; sleep 0.1; done
grep -q "LobCheat.* (Closet Cheater) is likely in your game" "$O" || fail "no warning for a cheater whose first check failed"
[ "$(grep -c "/player/online/000000000000400080000000000000c2" "$W/api-posts")" = 2 ] || fail "LobCheat wasn't checked twice: $(grep online "$W/api-posts")"
echo "ok  sniper finder: a shared-list sniper and a tagged cheater who left a lobby, a failed check tried again"
say "/prism set lobby snipers.on false" "/prism set lobby dodge.nicks true"
# /player shows their tags too
say "/player TagGuy"
screen_is prism.core.menu.PrismScreen
for _ in $(seq 1 120); do grep -q "panel/text .*Tags §cSniper §8(Urchin)" "$L" && break; sleep 0.1; done   # the answer waits up to 5 s for every list
panel_has "panel/text .*Tags §cSniper §8(Urchin)"
flag key 1
screen_is null
grep -q '"key": "dodge.parties"' "$C/lobby.schema.json" || fail "no Auto Dodge settings in the Pregame schema"
echo "ok  lobby: party joins and leaves, solos left alone, Auto Dodge for a party with a retry, stops on a world change, §k names aren't nicks, open queue, nicks (never your nicked teammates), tagged talkers (stats line, dodge, /player)"

# Auto requeue: off by default; on, your bed breaking queues the same mode (after you respawn), once a game
flag location "mini8B BEDWARS - BEDWARS_EIGHT_TWO Lighthouse"
wait_for "$L" "location .*mini8B"
flag system "Protect your bed and destroy the enemy beds."
flag system "BED DESTRUCTION > Your Bed was destroyed by Bob!"
sleep 2
grep -q "C01PacketChatMessage /play bedwars_eight_two" "$O" && fail "Auto requeue requeued while off"
say "/prism set lobby requeue.on true" "/prism set lobby requeue.with Map list"
flag location "mini8C BEDWARS - BEDWARS_EIGHT_TWO Lighthouse"
wait_for "$L" "location .*mini8C"
flag system "Protect your bed and destroy the enemy beds."
wait_for "$O" "Auto requeue is on.*\\[Not this game\\]"
flag system "Tester was killed by Bob."
flag system "BED DESTRUCTION > Your Bed was destroyed by Bob!"
wait_for "$O" "Bed gone.*requeueing once you respawn"
sleep 1
grep -q "C01PacketChatMessage /play bedwars_eight_two" "$O" && fail "Auto requeue didn't wait for the respawn"
flag title "§aRESPAWNED!"
wait_for "$O" "SERVER GOT C01PacketChatMessage /play bedwars_eight_two$"   # (no Map Queue: the same mode)
# Not this game, and the game end switch
flag location "mini8D BEDWARS - BEDWARS_EIGHT_TWO Lighthouse"
wait_for "$L" "location .*mini8D"
say "/prism set lobby requeue.end true"
flag system "Protect your bed and destroy the enemy beds."
sleep 2
say "/autorequeue game"
N=$(grep -c "C01PacketChatMessage /play bedwars_eight_two" "$O")
flag system "BED DESTRUCTION > Your Bed was destroyed by Bob!"
flag system "1st Killer - [MVP+] Bob - 3"
sleep 3
[ "$(grep -c "C01PacketChatMessage /play bedwars_eight_two" "$O")" = "$N" ] || fail "Auto requeue went after Not this game"
say "/prism set lobby requeue.on false"
echo "ok  auto requeue: off by default, bed gone after the respawn, same mode without Map Queue, Not this game"

# built-in Helpers: generator and event timers, traps, upgrades, effects, teammates; the shop helper
grep -q "enabled Helpers " "$L" || fail "built-in Helpers not enabled"
flag location "mini9A BEDWARS - BEDWARS_EIGHT_TWO Lighthouse"
wait_for "$L" "location .*mini9A"
flag system "Protect your bed and destroy the enemy beds."
# the timers go under the tab list's footer
footer_has() { for _ in $(seq 1 40); do tabkey; tabframe | grep -q "$1" && return 0; sleep 0.25; done; fail "tab footer never showed $1: $(tabframe | grep 'GAME TEXT' | tail -4)"; }
footer_has "GAME TEXT §b◆ §fDiamond I §f0:3[01]   §2◆ §fEmerald I §f1:3[56] at"
footer_has "GAME TEXT §7Beds gone §f\(30:00\|29:59\)"
flag stand "$(printf '20 66.5 20 §eTier §cII\n20 66.2 20 §b§lDiamond\n20 65.9 20 §eSpawns in §c9 §eseconds')"
footer_has "GAME TEXT §b◆ §fDiamond II §f0:0[789]"
flag sidebar "§fSudden Death in §a9:59"
footer_has "GAME TEXT §7Sudden death §f9:5[0-9]  §8·  §7Game end §f19:5[0-9] at"
tabframe | grep -q "Beds gone" && fail "a past event still shown"
flag system "Diamond Generators have been upgraded to Tier III"
footer_has "GAME TEXT §b◆ §fDiamond III §f0:1[012]"
# Visuals hides the store ad from the server's footer, and keeps the rest
flag tabfooter "$(printf '§bKills: §e0\n§aRanks, Boosters & MORE! §c§lSTORE.HYPIXEL.NET')"
footer_has "GAME TEXT §bKills: §e0"
tabframe | grep -q "STORE.HYPIXEL.NET" && fail "the store ad still shows"
# the status line goes in the action bar
flag system "$(printf 'Tester purchased Reveal Trap\nAlice purchased Sharpened Swords\nAlice purchased Reinforced Armor II\nTester purchased Golden Forge\nTester purchased Wool')"
wait_for "$O" "GAME ACTIONBAR §aTraps §fReveal §8| §fSharp §8· §fProt II §8· §fForge II$"
flag system "Reveal trap set off by Bob from Blue team!"
wait_for "$O" "GAME ACTIONBAR §fSharp §8· §fProt II §8· §fForge II$"
flag effect "1 600 1"
wait_for "$O" "GAME ACTIONBAR .* §8| §bSpeed II §f[23][0-9]s"
S0=$(grep -c "GAME SOUND" "$O")
flag effect "8 110 0"
wait_for "$O" "GAME ACTIONBAR .*§aJump §e[1-5]s"
for _ in $(seq 1 50); do [ "$(grep -c "GAME SOUND" "$O")" -gt "$S0" ] && break; sleep 0.1; done
[ "$(grep -c "GAME SOUND" "$O")" -gt "$S0" ] || fail "no sound as Jump Boost ran out"
flag system "Bob was killed by Alice. FINAL KILL!"
wait_card "Alice \[Teammate"
flag system "Alice was knocked into the void by Bob."
wait_for "$O" "GAME ACTIONBAR .*§fAlice §e[45]s"
flag system "Alice disconnected."
wait_for "$O" "GAME ACTIONBAR .*§7Alice §8DC"
# spectating: the server's Invisibility isn't timed
flag effect "14 30000 0"
wait_for "$O" "GAME ACTIONBAR .*§7Invis "
flag system "You have been eliminated!"
sleep 1.5
tail -n 400 "$O" | grep "GAME ACTIONBAR" | tail -1 | grep -q "Invis" && fail "effect timers shown while spectating"
# the Item Shop: what you can't afford dimmed, what you have marked; left clicks sent as middle clicks
flag shop 1
screen_is net.minecraft.client.gui.inventory.GuiChest
wait_for "$O" "GAME RECT 6055ff55 at 62,36"
wait_for "$O" "GAME RECT b0101014 at 80,36"
wait_for "$O" "GAME RECT b0101014 at 98,36"   # 10 iron with 4
grep -q "GAME RECT [0-9a-f]* at 26,36" "$O" && fail "an affordable item was tinted"
grep -q "GAME RECT [0-9a-f]* at 44,36" "$O" && fail "the shop's old \"don't have enough\" beat the emeralds you have now"
flag menuclick 10
wait_for "$O" "GAME CLICK 10 button 2 mode 3"
flag menuclick 40
wait_for "$O" "GAME CLICK 40 button 0 mode 0"
flag key 1
screen_is null
flag location "lobby9 BEDWARS lobby9 LOBBY -"
wait_for "$L" "location .*lobby9"
grep -q "\[helpers\].*\(failed\|error\)\|menu tints failed\|menu drawing not available" "$L" && fail "helpers errors in the log"
echo "ok  helpers: generator and event timers (holograms, sidebar, upgrades), traps, upgrades, effects, teammates, shop tints, middle clicks"

# built-in Visuals: the chat cleaner, chat tabs, search and faces; the hotbar slide; hitboxes in team colours
grep -q "enabled Visuals " "$L" || fail "built-in Visuals not enabled"
chatframe() { awk '/^GAME CHATFRAME$/{prev=cur; cur=""; next} /^GAME (CHATLINE|FACE|FACEBG)/{cur=cur $0 "\n"} END{printf "%s", prev}' "$O"; }
flag system "$(printf '%s\n' '§9Party §8> §b[MVP§c+§b] Bob§f: party hello' '§b[MVP§c+§b] Steve §6joined the lobby!' '§2Guild > §7Pal§f: guild hi' '§b[MVP§c+§b] Alice§f: hello all')"
wait_for "$O" "GAME CHAT 1 §b\[MVP§c+§b\] Alice§f: hello all"
grep -q "GAME CHAT 1 §9P §8> §b\[MVP§c+§b\] Bob§f: party hello" "$O" || fail "Party > not shortened"
grep -q "GAME CHAT 1 §2G > §7Pal§f: guild hi" "$O" || fail "Guild > not shortened"
grep "GAME CHAT" "$O" | grep -q "joined the lobby" && fail "a lobby join wasn't hidden"
say "/prism version"
wait_for "$O" "${TAG}§7Prism §f"
flag chatlog 1
flag openchat 1
screen_is net.minecraft.client.gui.GuiChat
sleep 0.5
F=$(chatframe)
# [Prism]: "Prism" drawn again over the game's letters, aqua to blue to pink (the shadow first, a quarter as bright)
G=$(grep "^GAME GLYPHS at 2 " "$O" | tail -2 || true)
echo "$G" | head -1 | grep -q "^GAME GLYPHS at 2 7.0=154040 .*=3d1640$" || fail "no shadow under the tag's gradient: $G"
echo "$G" | tail -1 | grep -q "^GAME GLYPHS at 2 6.0=55ffff .* 18.0=[0-9a-f]*ff .*=f457ff$" || fail "the [Prism] tag isn't drawn as a gradient: $G"
echo "$F" | grep -q "GAME CHATLINE §b\[MVP§c+§b\] Alice§f: hello all at 11$" || fail "no room for Alice's face: $F"
echo "$F" | grep -q "GAME FACE at 2," || fail "no face drawn: $F"
echo "$F" | grep -q "GAME FACEBG at 324,-[0-9]* to 333$" || fail "a line with a face didn't get a wider background: $F"
echo "$F" | grep -q "GAME CHATLINE §2G > §7Pal§f: guild hi at 2$" || fail "a line moved for a player not in the tab list: $F"
# a chat line arriving late moves Alice's row: work it out from a fresh frame and try again
for try in 1 2 3; do
  F=$(chatframe)
  ROW=$(echo "$F" | grep "^GAME CHATLINE" | grep -n "Alice§f: hello all" | cut -d: -f1)
  MY=$((208 - (ROW - 1) * 9))   # Alice's line (row 0 is the newest, at y 208)
  flag mouse "30 $MY"
  flag click "30 $MY"   # the word under the mouse is found past the face
  for _ in $(seq 1 20); do grep -q "GAME CHAT HOVER x=18 §b\[MVP§c+§b\] Alice" "$O" && break 2; sleep 0.1; done
done
wait_for "$O" "GAME CHAT HOVER x=18 §b\[MVP§c+§b\] Alice"
# the tabs sit at the right end of the input line; where each one is comes from the debug line
TABS_AT=$(grep "^PRISM CHAT TABS" "$O" | tail -1)
tab_at() { echo "$TABS_AT" | tr ' ' '\n' | grep "^$1=" | cut -d= -f2 | tr ',' ' '; }
[ -n "$(tab_at PARTY)" ] || fail "no chat tabs laid out: $TABS_AT"
[ "$(tab_at ALL | cut -d' ' -f2)" -ge 226 ] || fail "the chat tabs aren't on the input line: $TABS_AT"
flag click "$(tab_at PARTY)"   # the Party tab
sleep 0.5
F=$(chatframe)
echo "$F" | grep -q "party hello" || fail "the Party tab hid party chat: $F"
echo "$F" | grep -q "hello all\|guild hi" && fail "the Party tab showed other chat: $F"
flag click "$(tab_at PARTY)"   # Party again: back to All
sleep 0.5
chatframe | grep -q "hello all" || fail "All didn't come back"
flag click "$(tab_at PARTY)"   # Party, then the All tab
sleep 0.5
chatframe | grep -q "hello all" && fail "the Party tab showed other chat (second time)"
flag click "$(tab_at ALL)"
sleep 0.5
F=$(chatframe)
echo "$F" | grep -q "hello all" && echo "$F" | grep -q "guild hi" || fail "the All tab didn't bring the chat back: $F"
flag click "$(tab_at SEARCH)"   # Search, then type
flag chars "guild"
sleep 0.5
F=$(chatframe)
echo "$F" | grep -q "guild hi" || fail "search hid the match: $F"
echo "$F" | grep -q "hello all\|party hello" && fail "search showed other lines: $F"
flag key 28   # Enter sends nothing while searching
sleep 0.3
screen_is net.minecraft.client.gui.GuiChat
grep -q "SERVER GOT C01PacketChatMessage guild" "$O" && fail "a search was sent as chat"
flag key 1
screen_is null
sleep 0.3
flag chatlog 0
flag hotbarlog 1
flag slot 0
wait_for "$O" "GAME HOTBAR at 121$"
flag slot 8
wait_for "$O" "GAME HOTBAR at 281$"
grep "GAME HOTBAR at" "$O" | awk '$4 > 121 && $4 < 281' | grep -q . || fail "the hotbar's selection jumped instead of sliding"
flag hotbarlog 0
flag hitboxes 1
wait_for "$O" "GAME BOX 255 85 85"   # Alice (red team)
grep -q "GAME BOX 85 85 255" "$O" || fail "Bob's hitbox isn't blue"
grep -q "GAME BOX 255 0 0" "$O" || fail "the eye line lost its own colour"
grep -q "\[visuals\].*\(failed\|error\)\|chat faces failed\|chat filter failed\|hotbar slide failed\|hitbox colours failed\|gradient not available" "$L" && fail "visuals errors in the log"
# Mute lobby sounds: the server's sounds dropped in a main lobby only
say "/prism set visuals game.lobbymute on"
wait_for "$C/visuals.json" '"game.lobbymute": true'
flag location "lobby12 BEDWARS lobby12 LOBBY -"
wait_for "$L" "location .*lobby12"
sleep 0.3
SL=$(wc -l < "$O")
flag packets "S29PacketSoundEffect 00"
sleep 0.5
tail -n +$((SL+1)) "$O" | grep -q "GAME RECV CLIENTBOUND S29PacketSoundEffect" && fail "a lobby sound got through with Mute lobby sounds on"
flag location "mini12C BEDWARS - BEDWARS_EIGHT_ONE Lighthouse"
wait_for "$L" "location .*mini12C"
sleep 0.3
flag packets "S29PacketSoundEffect 00"
wait_for "$O" "GAME RECV CLIENTBOUND S29PacketSoundEffect"
echo "ok  visuals: shorter channels, hidden joins, chat tabs, search, faces (and hover past them), hotbar slide, team hitboxes, the [Prism] tag's gradient, lobby sounds muted"

# built-in Anticheat: the game's packets written back to bytes and read like a recording. Cheater
# blocks right after every hit (Auto Block-Hit, reason on hover, card); Mate does too but is on your team.
grep -q "enabled Anticheat " "$L" || fail "built-in Anticheat not enabled"
flag location "mini8A BEDWARS - BEDWARS_EIGHT_TWO Lighthouse"
wait_for "$L" "location .*mini8A"
sleep 1.2   # your name for the teammate rule is read once a second
flag packets "$(python3 "$ROOT/tests/anticheat-fight.py")"
wait_for "$O" "CHAT\[Client thread\]: ${TAG}§9Cheater §7flagged §dAuto Block-Hit §8(VL 2) §c\[WDR\] HOVER{§dAuto Block-Hit|.*|§9Cheater§7: §eVL 2|§7Blocked with their sword right after 10 of their last 10 hits"
wait_card "Cheater \[Cheat Auto Block-Hit (VL 2)\]"
sleep 0.3
grep -q "Mate §7flagged" "$O" && fail "a teammate was flagged"
say "/check Cheater"
wait_for "$O" "${TAG}§7Cheat checks §8» §7§9Cheater"
wait_for "$O" "§8├ §7Auto Block-Hit §8- §7§cflagged §8(VL 2) HOVER{§dAuto Block-Hit|.*|§7Last time: §fblocked with their sword"
wait_for "$O" "§8├ §7Auto Block §8- §7§eVL 1§8/2"
say "/check Nobody"
wait_for "$O" "Nothing seen from §.Nobody"
# the [WDR] button: /wdr goes once you've stood still for a second
grep -q "BUTTON{§c\[WDR\]|§7Report §fCheater §7to Hypixel|RUN_COMMAND /anticheat:check wdr Cheater}" "$O" || fail "no [WDR] button on the flag"
say "/anticheat:check wdr Cheater"
wait_for "$O" "Reporting §.Cheater"
wait_for "$O" "SERVER GOT C01PacketChatMessage /wdr Cheater cheating"
say "/anticheat:check wdr Cheater"
wait_for "$O" "§.Cheater §7was already reported this game"
grep -q '"key": "checks.blockhit"' "$C/anticheat.schema.json" || fail "no check switches in the Anticheat schema"
grep -q "\[anticheat\].*\(can't read\|check failed\)\|chat hover text not available" "$L" && fail "anticheat errors in the log"
echo "ok  anticheat: packets read back from the game, Auto Block-Hit flagged with its reason on hover and a card, teammate left alone, /check, [WDR] sends /wdr"

touch "$W/net/close"
wait_for "$W/home/logs/prism.log" "disconnect event"
echo "ok  disconnect event"
touch "$W/net/connect"   # leave a connection open for the re-inject check at the end
wait_for "$W/out.txt" "GAME connected"

# hot reload: replace the jar with a new version (different properties -> different file)
mkdir -p "$W/p2"; (cd "$W/p2" && unzip -q "$W/home/plugins/example.jar" && sed -i 's/version=1.4.0/version=1.4.1/' plugin.properties && jar cf "$W/example2.jar" .)
cp "$W/example2.jar" "$W/home/plugins/example.jar"
wait_for "$W/home/logs/prism.log" "enabled Example 1.4.1"
wait_for "$W/out.txt" "Reloaded §fExample"
grep -q "disabled Example 1.4.0" "$W/home/logs/prism.log" || fail "old version not disabled"
grep -q "is already" "$W/home/logs/prism.log" && fail "a reloaded plugin's old commands were left registered"
echo "ok  hot reload"

# Get plugins: the website's catalog in the menu and /prism install
flag type "/prism browse"
screen_is prism.core.menu.PrismScreen
click_on "card:example"   # Update to 1.5.0
wait_for "$W/home/logs/prism.log" "enabled Example 1.5.0"
wait_for "$W/home/logs/prism.log" "installed example 1.5.0"
[ "$(ls "$W/home/plugins" | grep -c example)" = 1 ] || fail "the update didn't replace example.jar"
hit "card:future" >/dev/null && fail "a plugin needing a newer Prism could be installed"
grep -q "card:elsewhere" "$W/home/logs/prism.log" && fail "a jar from another repo was listed"
grep -q "card:encoded" "$W/home/logs/prism.log" && fail "a jar with an encoded path was listed"
grep -q "card:stats" "$W/home/logs/prism.log" && fail "a catalog entry with a built-in id was listed"
flag key 1
screen_is null
flag type "/prism install tampered"
wait_for "$O" "Couldn't install Tampered: the download doesn't match the approved release"
ls "$W/home/plugins" | grep -q tampered && fail "a jar that doesn't match its pin was written"
flag type "/prism install example"
wait_for "$O" "Example 1.5.0 §7is already installed"
echo "ok  get plugins: menu update, pins checked, newer-Prism and other-repo entries refused"

# a broken plugin must not break the others
echo "not a jar" > "$W/home/plugins/broken.jar"
wait_for "$W/out.txt" "broken.jar failed to load"
echo "ok  broken plugin reported"
rm "$W/home/plugins/broken.jar"

# a jar dropped in by hand (not from the catalog) starts off until the player turns it on
mkdir -p "$W/stranger"; (cd "$W/stranger" && unzip -oq "$W/example2.jar" && sed -i 's/^id=example/id=stranger/; s/^name=Example/name=Stranger/' plugin.properties && jar cf "$W/stranger.jar" .)
cp "$W/stranger.jar" "$W/home/plugins/stranger.jar"
wait_for "$O" "Stranger isn't from the Prism catalog, so it's off"
grep -q "enabled Stranger" "$W/home/logs/prism.log" && fail "a hand-placed jar was turned on by itself"
grep -q '"untrusted": \["stranger"\]' "$C/prism.json" || fail "untrusted not saved for the app"
set_disabled "$C/prism.json" '[]'   # the player turns it on in the app
wait_for "$W/home/logs/prism.log" "enabled Stranger"
python3 -c 'import json,sys; m=json.load(open(sys.argv[1])); sys.exit(0 if "stranger" in m["trusted"] and "stranger" not in m["untrusted"] else 1)' "$C/prism.json" || fail "turning it on didn't trust it"
rm "$W/home/plugins/stranger.jar"
wait_for "$W/home/logs/prism.log" "disabled Stranger"
echo "ok  plugin trust: hand-placed jars start off, turning one on trusts it"

rm "$W/home/plugins/example.jar" "$W/home/plugins/hooktest.jar"
wait_for "$W/home/logs/prism.log" "disabled Example 1.5.0"
echo "ok  plugin removed"

flag bind 157   # leave the menu open: unloading must close it
screen_is prism.core.menu.PrismScreen
touch "$W/home/bin/unload-$GAME"
wait_for "$W/home/logs/agent.log" "unloaded"
grep -q "stopped" "$W/home/logs/prism.log" 2>/dev/null || grep -q "stopped" "$W/home/logs/prism.old.log" || fail "core not stopped"
kill -0 $GAME || fail "game died after unload"
screen_is null
grep -q "GL delete texture" "$O" || fail "font textures not freed on unload"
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
for _ in $(seq 1 100); do tail -n +$((LINES+1)) "$W/out.txt" | grep -q "with §fExample" && break; sleep 0.1; done
tail -n +$((LINES+1)) "$W/out.txt" | grep -q "with §fExample" || fail "re-inject didn't load"
for _ in $(seq 1 50); do grep -q "hooks placed: 33" "$W/home/logs/prism.log" && break; sleep 0.1; done
grep -q "hooks placed: 33" "$W/home/logs/prism.log" || fail "hooks not placed after re-inject"
wait_for "$W/home/logs/prism.log" "enabled, connected=true server=embedded"   # attached to the open connection
echo "ok  injected again, hooks placed again"

# started with the game (-agentpath, as the app's Start buttons do through JAVA_TOOL_OPTIONS): the core
# starts once Java is up, Minecraft's classes are kept as loaded, and hooks a class rejects are tried again
kill $GAME 2>/dev/null; wait $GAME 2>/dev/null || true
java -Dprism.test.dropFrames=net/minecraft/client/gui/GuiNewChat -Dprism.test.badHook=chat-draw \
    -Dfake.net="$W/net" -Dfake.keys="$W/keys" -Djava.awt.headless=true -Dstdout.encoding=UTF-8 -Dfile.encoding=UTF-8 \
    "-agentpath:$ROOT/target/debug/libprism_agent.so=$W/home|$W/home/bin/prism-core.jar" \
    -cp "$W/classes/launcher" launcher.Launcher "$W/game.jar" "$NETTY" > "$W/out.txt" 2>&1 &
GAME=$!
wait_for "$W/home/logs/agent.log" "loaded with the game (pid $GAME)"
grep -q "keeping original game classes" "$W/home/logs/agent.log" || fail "game classes not kept at launch"
for _ in $(seq 1 100); do grep -q "with §fExample" "$W/out.txt" && break; sleep 0.1; done
grep -q "with §fExample" "$W/out.txt" || fail "the core didn't start when launched with the game"
for _ in $(seq 1 50); do grep -q "hooks placed: " "$W/home/logs/prism.log" && break; sleep 0.1; done
grep -q "hooks in net/minecraft/client/gui/GuiNewChat: JVMTI [0-9]*, trying again with frames worked out again" "$W/home/logs/prism.log" \
    || fail "a class that failed verification wasn't tried again: $(grep -i 'hook' "$W/home/logs/prism.log" | tail -20)"
grep -q "hook chat-draw: not placed (breaks the class: JVMTI " "$W/home/logs/prism.log" || fail "the hook that breaks its class wasn't singled out"
grep -q "hook chat-line: ok" "$W/home/logs/prism.log" || fail "the other hooks in that class weren't placed"
grep -q "hooks placed: 32" "$W/home/logs/prism.log" || fail "not 32 of 33 hooks placed: $(grep 'hooks placed' "$W/home/logs/prism.log")"
touch "$W/home/bin/unload-$GAME"
wait_for "$W/home/bin/status-$GAME" "stayed loaded"
kill -0 $GAME || fail "game died after unloading a launched Prism"
echo "ok  started with the game: core at start, classes kept, frames worked out again, a breaking hook left out, stays loaded after unload"
echo "ALL PASSED"
