package net.minecraft.client.network;
public class NetworkPlayerInfo {
    private final com.mojang.authlib.GameProfile profile;
    private final int ping;
    private final net.minecraft.world.WorldSettings.GameType type;
    private final net.minecraft.util.IChatComponent displayName;
    public NetworkPlayerInfo(com.mojang.authlib.GameProfile profile, int ping, net.minecraft.world.WorldSettings.GameType type, net.minecraft.util.IChatComponent displayName) {
        this.profile = profile; this.ping = ping; this.type = type; this.displayName = displayName;
    }
    public com.mojang.authlib.GameProfile getGameProfile() { return profile; }
    public net.minecraft.util.ResourceLocation getLocationSkin() { return new net.minecraft.util.ResourceLocation("skin"); }
    public int getResponseTime() { return ping; }
    public net.minecraft.world.WorldSettings.GameType getGameType() { return type; }
    public net.minecraft.util.IChatComponent getDisplayName() { return displayName; }
    public net.minecraft.scoreboard.ScorePlayerTeam getPlayerTeam() {
        return net.minecraft.client.Minecraft.getMinecraft().theWorld.getScoreboard().getPlayersTeam(profile.getName());
    }
}
