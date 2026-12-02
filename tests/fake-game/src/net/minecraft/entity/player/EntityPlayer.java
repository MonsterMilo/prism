package net.minecraft.entity.player;
import com.mojang.authlib.GameProfile;
public abstract class EntityPlayer extends net.minecraft.entity.EntityLivingBase {
    public InventoryPlayer inventory = new InventoryPlayer();
    public int experienceLevel;
    private final GameProfile gameProfile;
    protected net.minecraft.util.FoodStats foodStats = new net.minecraft.util.FoodStats();
    public EntityPlayer(GameProfile profile) { this.gameProfile = profile; this.entityUniqueID = profile.getId(); }
    public GameProfile getGameProfile() { return gameProfile; }
    public boolean isWearing(EnumPlayerModelParts part) { return part == EnumPlayerModelParts.HAT; }
    /** The name with its team's prefix and suffix, as name tags show it. */
    public net.minecraft.util.IChatComponent getDisplayName() {
        net.minecraft.scoreboard.ScorePlayerTeam t = net.minecraft.client.Minecraft.getMinecraft().theWorld.getScoreboard().getPlayersTeam(gameProfile.getName());
        String n = gameProfile.getName();
        return new net.minecraft.util.ChatComponentText(t == null ? n : t.getColorPrefix() + n + t.getColorSuffix());
    }
    public net.minecraft.util.FoodStats getFoodStats() { return foodStats; }
    public net.minecraft.item.ItemStack getHeldItem() { return inventory.mainInventory[inventory.currentItem]; }
}
