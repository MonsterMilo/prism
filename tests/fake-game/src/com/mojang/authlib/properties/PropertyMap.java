package com.mojang.authlib.properties;
/** Like authlib's (a Guava Multimap of name to properties). */
public class PropertyMap {
    private final java.util.Map<String, java.util.List<Property>> map = new java.util.HashMap<>();
    public java.util.Collection<Property> get(Object key) {
        java.util.List<Property> l = map.get(key);
        return l == null ? new java.util.ArrayList<Property>() : l;
    }
    public boolean put(String key, Property value) { return map.computeIfAbsent(key, k -> new java.util.ArrayList<>()).add(value); }
}
