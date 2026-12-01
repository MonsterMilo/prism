package net.minecraft.entity;
public class EntityList {
    /** The game's name for the entity's type; null for players and a few others. */
    public static String getEntityString(Entity e) {
        if (e instanceof net.minecraft.entity.item.EntityItem) return "Item";
        if (e instanceof net.minecraft.entity.item.EntityArmorStand) return "ArmorStand";
        return null;
    }
}
