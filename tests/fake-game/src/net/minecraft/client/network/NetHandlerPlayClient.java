package net.minecraft.client.network;
import net.minecraft.client.Minecraft;
import net.minecraft.network.NetworkManager;
import net.minecraft.network.play.server.S02PacketChat;
public class NetHandlerPlayClient {
    private final NetworkManager manager;
    public NetHandlerPlayClient(NetworkManager manager) { this.manager = manager; }
    public NetworkManager getNetworkManager() { return manager; }
    public final java.util.Map<java.util.UUID, NetworkPlayerInfo> playerInfoMap = new java.util.LinkedHashMap<>();
    public java.util.Collection<NetworkPlayerInfo> getPlayerInfoMap() { return playerInfoMap.values(); }
    public NetworkPlayerInfo getPlayerInfo(java.util.UUID id) { return playerInfoMap.get(id); }
    public NetworkPlayerInfo getPlayerInfo(String name) {
        for (NetworkPlayerInfo i : playerInfoMap.values()) if (i.getGameProfile().getName().equals(name)) return i;
        return null;
    }

    /** Like Minecraft's: called on the network thread first, which only re-queues it on the client thread. */
    public void handleChat(final S02PacketChat p) {
        Minecraft mc = Minecraft.getMinecraft();
        if (!mc.isCallingFromMinecraftThread()) {
            mc.addScheduledTask(() -> handleChat(p));
            return;
        }
        System.out.println("GAME CHAT " + p.getType() + " " + p.getChatComponent().getFormattedText());
        if (p.getType() != 2 && mc.ingameGUI != null) mc.ingameGUI.getChatGUI().serverLine(p.getChatComponent());
    }
}
