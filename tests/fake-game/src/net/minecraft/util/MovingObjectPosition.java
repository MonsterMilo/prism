package net.minecraft.util;
public class MovingObjectPosition {
    public final net.minecraft.entity.Entity entityHit;
    public final Vec3 hitVec;
    public MovingObjectPosition(net.minecraft.entity.Entity entity, Vec3 hit) { entityHit = entity; hitVec = hit; }
}
