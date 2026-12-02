package prism.api.nametag;

/**
 * Lines above players' name tags, drawn by the game itself (same distance, walls and hiding rules
 * as the name). Lines stack upward in the order plugins add them, and only for players who have
 * something set.
 *
 * <pre>{@code
 * NametagLine stats = ctx.nametags().line("stats");
 * stats.set(player.uuid(), "§6[1234✫] §7FKDR §a3.21");
 * }</pre>
 */
public interface Nametags {
    /** The line with this id, added above the others if it's new. */
    NametagLine line(String id);
}
