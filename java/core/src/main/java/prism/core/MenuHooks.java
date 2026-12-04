package prism.core;

import java.lang.reflect.Method;

import prism.api.Logger;
import prism.api.event.ContainerClickEvent;
import prism.api.event.ContainerDrawEvent;
import prism.core.game.MenuSnap;
import prism.core.game.Remap;

/** Chest menus for plugins: tints over their slots, and their clicks (which may become middle clicks). */
final class MenuHooks {
    private final GameImpl game;
    private final Bus bus;
    private final String mappings;
    private final ClassLoader loader;
    private final Logger log = CoreLog.forSource("menus");
    private Method disableDepth, enableDepth;
    private boolean resolved, broken;

    MenuHooks(GameImpl game, Bus bus, String mappings, ClassLoader loader) {
        this.game = game;
        this.bus = bus;
        this.mappings = mappings;
        this.loader = loader;
    }

    // The menu read once a tick, not every frame (it's every slot's item, by reflection)
    private Object lastScreen;
    private long lastTick = -1;
    private MenuSnap lastMenu;

    void drawn(Object screen) {
        if (!bus.hasListeners(ContainerDrawEvent.class)) return;
        long tick = ClientThread.ticks();
        if (screen != lastScreen || tick != lastTick) {
            lastMenu = game.containerOf(screen);
            lastScreen = screen;
            lastTick = tick;
        }
        MenuSnap menu = lastMenu;
        if (menu == null) return;
        ContainerDrawEvent e = bus.post(new ContainerDrawEvent(menu));
        boolean any = false;
        for (int i = 0; i < menu.size() && !any; i++) any = e.tintOf(i) != 0;
        if (!any || !resolve()) return;
        try {
            disableDepth.invoke(null);   // over the items, like the game's own hover highlight
            for (int i = 0; i < menu.size(); i++) {
                int tint = e.tintOf(i);
                if (tint != 0) game.draw().rect(menu.x(i), menu.y(i), menu.x(i) + 16, menu.y(i) + 16, tint);
            }
            enableDepth.invoke(null);
        } catch (Exception ex) {
            broken = true;
            log.error("menu tints failed", ex);
        }
    }

    boolean clicked(Object[] args) {
        if (!bus.hasListeners(ContainerClickEvent.class)) return false;
        MenuSnap menu = game.containerOf(args[0]);
        if (menu == null) return false;
        ContainerClickEvent e = bus.post(new ContainerClickEvent(menu, (Integer) args[1], (Integer) args[2], (Integer) args[3]));
        if (e.isCancelled()) return true;
        args[2] = e.button();
        args[3] = e.mode();
        return false;
    }

    private synchronized boolean resolve() {
        if (resolved || broken) return resolved;
        try {
            Class<?> gl = Class.forName(Remap.cls(mappings, "net.minecraft.client.renderer.GlStateManager"), false, loader);
            disableDepth = gl.getMethod(Remap.member(mappings, "disableDepth", "func_179097_i"));
            enableDepth = gl.getMethod(Remap.member(mappings, "enableDepth", "func_179126_j"));
            resolved = true;
        } catch (Throwable t) {
            broken = true;
            log.error("menu drawing not available", t);
        }
        return resolved;
    }
}
