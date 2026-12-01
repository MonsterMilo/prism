package net.minecraft.world;
public class World {
    public final java.util.List<net.minecraft.entity.player.EntityPlayer> playerEntities = new java.util.ArrayList<>();
    public final WorldProvider provider = new WorldProvider();
    private final net.minecraft.scoreboard.Scoreboard worldScoreboard = new net.minecraft.scoreboard.Scoreboard();
    public long getWorldTime() { return 6000; }
    public net.minecraft.scoreboard.Scoreboard getScoreboard() { return worldScoreboard; }
}
