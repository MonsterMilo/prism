package net.minecraft.entity;
public class Entity {
    private static int nextId = 100;
    private final int entityId = nextId++;
    protected java.util.UUID entityUniqueID = java.util.UUID.randomUUID();
    public double posX, posY, posZ;
    public float rotationYaw, rotationPitch;
    public boolean onGround = true;
    public boolean sneaking, sprinting, invisible;
    protected String customName = "";
    public String getCustomNameTag() { return customName; }
    public int getEntityId() { return entityId; }
    public java.util.UUID getUniqueID() { return entityUniqueID; }
    public boolean isSneaking() { return sneaking; }
    public boolean isSprinting() { return sprinting; }
    public boolean isInvisible() { return invisible; }
    public net.minecraft.util.IChatComponent getDisplayName() { return new net.minecraft.util.ChatComponentText(customName); }
}
