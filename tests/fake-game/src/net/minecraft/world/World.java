package net.minecraft.world;
public class World {
    public final java.util.List<net.minecraft.entity.player.EntityPlayer> playerEntities = new java.util.ArrayList<>();
    public final WorldProvider provider = new WorldProvider();
    private final net.minecraft.scoreboard.Scoreboard worldScoreboard = new net.minecraft.scoreboard.Scoreboard();
    public final java.util.List<net.minecraft.entity.Entity> loadedEntityList = new java.util.ArrayList<>();
    public final java.util.Map<net.minecraft.util.BlockPos, net.minecraft.block.state.IBlockState> blocks = new java.util.HashMap<>();
    public net.minecraft.block.state.IBlockState getBlockState(net.minecraft.util.BlockPos pos) {
        net.minecraft.block.state.IBlockState s = blocks.get(pos);
        return s != null ? s : net.minecraft.block.Block.AIR.state(0);
    }
    public long getWorldTime() { return 6000; }
    public net.minecraft.entity.player.EntityPlayer getPlayerEntityByUUID(java.util.UUID id) {
        for (net.minecraft.entity.player.EntityPlayer p : playerEntities) if (p.getGameProfile().getId().equals(id)) return p;
        return null;
    }
    public net.minecraft.entity.Entity getEntityByID(int id) {
        for (net.minecraft.entity.Entity e : loadedEntityList) if (e.getEntityId() == id) return e;
        return null;
    }
    public net.minecraft.scoreboard.Scoreboard getScoreboard() { return worldScoreboard; }
}
