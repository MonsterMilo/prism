# Game names

Prism reads the game with reflection, so it needs every member's name under each naming scheme:
MCP (Lunar), SRG (Forge) and vanilla's obfuscated names. `names.txt` lists them by MCP name and
`gen.py` writes `java/core/src/main/java/prism/core/game/Names.java` from the MCP 1.8.9 mappings.

1. Get the mappings from `maven.minecraftforge.net` and unzip them:
   `de/oceanlabs/mcp/mcp_stable/22-1.8.9/mcp_stable-22-1.8.9.zip` and
   `de/oceanlabs/mcp/mcp/1.8.9/mcp-1.8.9-srg.zip`.
2. Add the member to `names.txt`, then run `python3 tools/game-names/gen.py <stable dir> <srg dir>`.
3. Check the vanilla names against a real 1.8.9 client jar (from the launcher):
   `java -cp asm.jar:asm-tree.jar tools/game-names/Verify.java client.jar`
4. Optionally run the reader on the real vanilla classes (needs the 1.8.9 libraries in one folder):
   `java -cp java/core/build/libs/prism-core.jar tools/game-names/VanillaCheck.java client.jar libs <stable dir> <srg dir>`

Run them from the repository root.

## Hooks, chat, menu and drawing on vanilla

The core names the members and classes it uses by their SRG and MCP names. `vanilla.py` finds them in
the core's sources and writes their vanilla names to `java/core/src/main/java/prism/core/game/Vanilla.java`:

    python3 tools/game-names/vanilla.py <srg dir>

Run it whenever the core starts using a new game member or class.
