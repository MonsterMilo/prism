package prism.api.tags;

import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * A player in your game is on a blacklist or has a high sniper score. Posted on the client thread
 * by the built-in Blacklist Tags plugin, once per player per game, when their tags or score are
 * first known, so other plugins can act on risky players (the sniper finder keeps a list of them).
 * <p>May change in a minor version.
 */
public final class PlayerTaggedEvent {
    private final UUID account;
    private final String name;
    private final int points, statPoints;
    private final List<String> tags;

    public PlayerTaggedEvent(UUID account, String name, int points, int statPoints, List<String> tags) {
        this.account = account;
        this.name = name;
        this.points = points;
        this.statPoints = statPoints;
        this.tags = tags == null ? Collections.<String>emptyList() : Collections.unmodifiableList(tags);
    }

    /** Their real account (a denicked player's, not the nick's). */
    public UUID account() { return account; }

    public String name() { return name; }

    /** Their sniper score (Blacklist Tags shades a row from 50, darker from 150). */
    public int points() { return points; }

    /** The part of their score from their Hypixel stats alone (not from tags). */
    public int statPoints() { return statPoints; }

    /** Their tag types, like "Sniper" or "Cheater", one per source that tagged them; empty for a score alone. */
    public List<String> tags() { return tags; }
}
