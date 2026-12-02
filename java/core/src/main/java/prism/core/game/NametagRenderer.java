package prism.core.game;

import java.util.List;
import java.util.UUID;

import prism.api.Logger;

/**
 * Plugins' lines above players' name tags. Called right after the game drew a label
 * ({@code Render.renderLivingLabel}): when it was a player's name, each line is drawn the same way,
 * one row higher, so it keeps the name's distance, walls and hiding rules.
 */
public final class NametagRenderer {
    /** Lines for a player, bottom first; and whether any player has one. */
    public interface Model {
        List<String> above(UUID player);

        boolean any();
    }

    /** One label row in the world: the font's height times 1.15, at the game's label scale (as RenderPlayer steps over the score). */
    private static final double ROW = 9 * 1.15 * 0.02666667;
    private final Mapped m;
    private final Logger log;
    private boolean failed, drawing;
    private Class<?> player;

    public NametagRenderer(String mappings, ClassLoader loader, Logger log) {
        this.m = new Mapped(mappings, loader);
        this.log = log;
    }

    public void label(Object render, Object entity, String text, double x, double y, double z, int max, Model model) {
        if (failed || drawing || text == null || !model.any()) return;
        try {
            if (player == null) player = m.cls("EntityPlayer");
            if (!player.isInstance(entity)) return;
            List<String> lines = model.above((UUID) m.call("Entity#getUniqueID", entity));
            if (lines.isEmpty()) return;
            // only above the name itself, not the score under it or another label
            if (!text.equals(m.call("IChatComponent#getFormattedText", m.call("Entity#getDisplayName", entity)))) return;
            drawing = true;
            for (int i = 0; i < lines.size(); i++) m.call("Render#renderLivingLabel", render, entity, lines.get(i), x, y + ROW * (i + 1), z, max);
        } catch (Throwable t) {
            failed = true;
            log.error("can't draw lines above name tags on this client", t);
        } finally {
            drawing = false;
        }
    }
}
