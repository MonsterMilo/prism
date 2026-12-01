# Testing on real vanilla and Forge 1.8.9

Not part of CI (it needs the game's files). `server.py` is a tiny stand-in 1.8.9 server: it logs you
in offline, sends a stone floor, echoes chat and prints what it gets.

1. `python3 tests/vanilla/server.py 25599 <control dir>` (write lines to `<control dir>/say` to send chat).
2. Start the 1.8.9 client (vanilla: `net.minecraft.client.main.Main ... --server 127.0.0.1 --port 25599`;
   Forge: `net.minecraft.launchwrapper.Launch ... --tweakClass net.minecraftforge.fml.common.launcher.FMLTweaker`,
   then Direct Connect). On Linux, set `useNativeTransport:false` in `options.txt` (old Netty's epoll fails on new Java).
3. Load the agent: `jcmd <pid> JVMTI.agent_load <libprism_agent.so> "<home>|<home>/bin/prism-core.jar"`
   (Java 9+), or the Attach API's `VirtualMachine.loadAgentPath` on Java 8.
4. `<home>/logs/prism.log` should show the names (`notch` or `srg`) and `hooks placed: 9` (vanilla) or `10` (Forge).
