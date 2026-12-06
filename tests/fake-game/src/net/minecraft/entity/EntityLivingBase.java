package net.minecraft.entity;
public abstract class EntityLivingBase extends Entity {
    public float health = 20, absorption;
    public float getHealth() { return health; }
    public float getMaxHealth() { return 20; }
    public float getAbsorptionAmount() { return absorption; }
    public final java.util.Map<Integer, net.minecraft.potion.PotionEffect> effects = new java.util.concurrent.ConcurrentHashMap<>();
    public java.util.Collection<net.minecraft.potion.PotionEffect> getActivePotionEffects() { return effects.values(); }
    public abstract net.minecraft.item.ItemStack getHeldItem();
    public void swingItem() { System.out.println("GAME SWING"); }
}
