package net.minecraft.network.play.client;
public class C05PacketPlayerLook implements net.minecraft.network.Packet {
    public final float yaw, pitch;
    public C05PacketPlayerLook(float yaw, float pitch) { this.yaw = yaw; this.pitch = pitch; }
    @Override public String toString() { return String.format(java.util.Locale.ROOT, "%.1f %.1f", yaw, pitch); }
}
