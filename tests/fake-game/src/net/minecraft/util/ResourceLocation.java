package net.minecraft.util;

public class ResourceLocation {
    private final String path;

    public ResourceLocation(String path) { this.path = path; }

    @Override
    public String toString() { return "minecraft:" + path; }
}
