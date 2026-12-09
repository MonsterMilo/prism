package prism.api.stats;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Asks the built-in Stats plugin for one player's Bed Wars numbers. Post it on the client thread; if
 * Stats is on and has a way to look players up, it {@link #take() takes} it and completes
 * {@link #answer()} on the client thread with what it found within a few seconds (its saved answer
 * when it has one: nothing is asked twice). Nobody took it when {@link #taken()} is false after posting.
 * <p>May change in a minor version.
 */
public final class StatsRequest {
    private final UUID account;
    private final String name;
    private final CompletableFuture<Answer> answer = new CompletableFuture<>();
    private volatile boolean taken;

    public StatsRequest(UUID account, String name) {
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

    public CompletableFuture<Answer> answer() { return answer; }

    /** Overall Bed Wars stars and FKDR, and FKDR over the monthly period; NaN where not known. */
    public static final class Answer {
        private final double stars, fkdr, monthFkdr;

        public Answer(double stars, double fkdr, double monthFkdr) {
            this.stars = stars;
            this.fkdr = fkdr;
            this.monthFkdr = monthFkdr;
        }

        public double stars() { return stars; }

        public double fkdr() { return fkdr; }

        /** NaN without a monthly stats key, or when they played no Bed Wars in the period. */
        public double monthFkdr() { return monthFkdr; }
    }
}
