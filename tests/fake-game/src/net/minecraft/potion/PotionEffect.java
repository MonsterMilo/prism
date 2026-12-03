package net.minecraft.potion;
public class PotionEffect {
    private final int id, amplifier;
    public int duration;
    public PotionEffect(int id, int duration, int amplifier) { this.id = id; this.duration = duration; this.amplifier = amplifier; }
    public int getPotionID() { return id; }
    public int getDuration() { return duration; }
    public int getAmplifier() { return amplifier; }
}
