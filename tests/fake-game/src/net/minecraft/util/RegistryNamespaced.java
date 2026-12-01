package net.minecraft.util;
public class RegistryNamespaced {
    /** The game returns a ResourceLocation; its toString is the same text. */
    public Object getNameForObject(Object item) {
        try {
            java.lang.reflect.Field f = item.getClass().getDeclaredField("id");
            f.setAccessible(true);
            return "minecraft:" + f.get(item);
        } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
    }
}
