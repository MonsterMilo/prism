package prism.core;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

import prism.api.Logger;
import prism.core.game.Remap;

/**
 * Plays the game's own sounds for alerts:
 * {@code mc.getSoundHandler().playSound(PositionedSoundRecord.create(new ResourceLocation(name), pitch))}.
 */
final class Sounds {
    private final String mappings;
    private final ClassLoader loader;
    private final Logger log;
    private Method soundHandler, create, play;
    private Constructor<?> resource;
    private boolean resolved, broken;

    Sounds(String mappings, ClassLoader loader, Logger log) {
        this.mappings = mappings;
        this.loader = loader;
        this.log = log;
    }

    /** Plays {@code name} (e.g. "note.pling") at {@code pitch}. Safe from any thread. */
    void play(String name, float pitch) {
        ClientThread.run(() -> {
            if (!resolve()) return;
            try {
                Object mc = ClientThread.minecraft();
                if (mc == null) return;
                Object handler = soundHandler.invoke(mc);
                if (handler == null) return;
                play.invoke(handler, create.invoke(null, resource.newInstance(name), Math.max(0.5f, Math.min(2f, pitch))));
            } catch (Throwable t) {
                log.warn("can't play sound " + name + ": " + t);
            }
        });
    }

    private boolean resolve() {
        if (resolved || broken) return resolved;
        try {
            Class<?> mc = ClientThread.minecraftClass();
            Class<?> record = Class.forName(Remap.cls(mappings, "net.minecraft.client.audio.PositionedSoundRecord"), false, loader);
            Class<?> location = Class.forName(Remap.cls(mappings, "net.minecraft.util.ResourceLocation"), false, loader);
            Class<?> sound = Class.forName(Remap.cls(mappings, "net.minecraft.client.audio.ISound"), false, loader);
            soundHandler = mc.getDeclaredMethod(Remap.member(mappings, "getSoundHandler", "func_147118_V"));
            create = record.getDeclaredMethod(Remap.member(mappings, "create", "func_147674_a"), location, float.class);
            play = soundHandler.getReturnType().getDeclaredMethod(Remap.member(mappings, "playSound", "func_147682_a"), sound);
            resource = location.getConstructor(String.class);
            soundHandler.setAccessible(true);
            create.setAccessible(true);
            play.setAccessible(true);
            resolved = true;
        } catch (Throwable t) {
            broken = true;
            log.error("sounds not available for " + mappings + " names", t);
        }
        return resolved;
    }
}
