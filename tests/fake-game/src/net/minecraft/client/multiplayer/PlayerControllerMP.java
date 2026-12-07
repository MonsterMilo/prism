package net.minecraft.client.multiplayer;
/** Prints what the player did, as the server would see it. */
public class PlayerControllerMP {
    public net.minecraft.world.WorldSettings.GameType getCurrentGameType() { return net.minecraft.world.WorldSettings.GameType.SURVIVAL; }
    public boolean sendUseItem(net.minecraft.entity.player.EntityPlayer player, net.minecraft.world.World world, net.minecraft.item.ItemStack item) {
        System.out.println("GAME USE " + item.getDisplayName());
        if (item.getDisplayName().contains("Teleport Stick")) net.minecraft.client.Minecraft.teleportStick();
        return false;   // as the real game answers for a stick: the stack didn't change
    }
    public void attackEntity(net.minecraft.entity.player.EntityPlayer player, net.minecraft.entity.Entity target) {
        System.out.println("GAME ATTACK " + target.getEntityId());
    }
    public boolean interactWithEntitySendPacket(net.minecraft.entity.player.EntityPlayer player, net.minecraft.entity.Entity target) {
        System.out.println("GAME INTERACT " + target.getEntityId());
        net.minecraft.client.Minecraft.npcClicked(target);
        return false;
    }
    public boolean isPlayerRightClickingOnEntity(net.minecraft.entity.player.EntityPlayer player, net.minecraft.entity.Entity target,
            net.minecraft.util.MovingObjectPosition hit) {
        System.out.println("GAME INTERACT_AT " + target.getEntityId() + " " + (hit.entityHit == target));
        return false;
    }
}
