package com.mojang.authlib;
public class GameProfile {
    private final java.util.UUID id; private final String name;
    private final com.mojang.authlib.properties.PropertyMap properties = new com.mojang.authlib.properties.PropertyMap();
    public GameProfile(java.util.UUID id, String name) { this.id = id; this.name = name; }
    public java.util.UUID getId() { return id; }
    public String getName() { return name; }
    public com.mojang.authlib.properties.PropertyMap getProperties() { return properties; }
}
