package net.minecraft.entity;
public abstract class EntityLivingBase extends Entity {
    public float health = 20, absorption;
    public float getHealth() { return health; }
    public float getMaxHealth() { return 20; }
    public float getAbsorptionAmount() { return absorption; }
    public abstract net.minecraft.item.ItemStack getHeldItem();
}
