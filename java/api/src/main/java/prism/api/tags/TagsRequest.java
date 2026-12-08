package prism.api.tags;

import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Asks the built-in Blacklist Tags plugin about one player who isn't in the tab list (someone who
 * talked in a pregame lobby, or a /player lookup). Post it on the client thread; if Blacklist Tags is
 * on, it {@link #take() takes} it, looks the player up in every blacklist in use (each once: the same
 * player isn't asked again when the game starts) and completes {@link #answer()} on the client thread.
 * Nobody took it when {@link #taken()} is false after posting: no tags to wait for.
 * <p>May change in a minor version.
 */
public final class TagsRequest {
    private final UUID account;
    private final String name;
    private final CompletableFuture<Answer> answer = new CompletableFuture<>();
    private volatile boolean taken;

    public TagsRequest(UUID account, String name) {
        if (account == null) throw new IllegalArgumentException("account");
        this.account = account;
        this.name = name == null ? "" : name;
    }

    public UUID account() { return account; }

    public String name() { return name; }

    /** Whether a plugin is answering it. */
    public boolean taken() { return taken; }

    /** Called by the plugin answering it. */
    public void take() { taken = true; }

    /** Their tags, once every blacklist answered (or a few seconds passed). */
    public CompletableFuture<Answer> answer() { return answer; }

    /** What the blacklists said. */
    public static final class Answer {
        private final List<String> shown;
        private final String hover;
        private final int points;

        public Answer(List<String> shown, String hover, int points) {
            this.shown = shown == null ? Collections.<String>emptyList() : Collections.unmodifiableList(shown);
            this.hover = hover == null ? "" : hover;
            this.points = points;
        }

        /** Each tag for chat, coloured, with its blacklist: "§cSniper §8(Urchin)". Empty: no tags. */
        public List<String> shown() { return shown; }

        /** Every tag with its reason, for a hover box ("" without tags). */
        public String hover() { return hover; }

        /** Their sniper score from tags and stats. */
        public int points() { return points; }
    }
}
