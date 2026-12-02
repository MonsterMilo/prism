package net.minecraft.client.audio;

import net.minecraft.util.ResourceLocation;

public class PositionedSoundRecord implements ISound {
    private final ResourceLocation location;
    public final float pitch;

    private PositionedSoundRecord(ResourceLocation location, float pitch) {
        this.location = location;
        this.pitch = pitch;
    }

    public static PositionedSoundRecord create(ResourceLocation location, float pitch) { return new PositionedSoundRecord(location, pitch); }

    public ResourceLocation getSoundLocation() { return location; }
}
