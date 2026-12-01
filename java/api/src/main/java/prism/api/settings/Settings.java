package prism.api.settings;

import java.util.List;

/**
 * A plugin's settings, shown on its page in the desktop app and the in-game menu, grouped in
 * sections. Declare them in {@code onEnable}:
 *
 * <pre>{@code
 * Section hud = ctx.settings().section("hud", "HUD");
 * Setting<Boolean> show = hud.toggle("show", "Show label", true).describe("Draws the label");
 * Setting<Integer> color = hud.color("color", "Colour", 0xFFB37DFF);
 * ctx.events().on(RenderOverlayEvent.class, e -> { if (show.get()) ... });
 * }</pre>
 */
public interface Settings {
    /** The section with this key, created the first time. */
    Section section(String key, String label);

    List<Section> sections();

    /** Every setting, in the order they were added. */
    List<Setting<?>> all();

    /** The setting with this full key ({@code "section.key"}), or null. */
    Setting<?> get(String key);
}
