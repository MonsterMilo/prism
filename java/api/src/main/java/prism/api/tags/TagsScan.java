package prism.api.tags;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Asks the built-in Blacklist Tags plugin which of up to 100 players Aurora tags (a free blacklist),
 * without showing anything: players seen in a lobby, say. Post it on the client thread; if Blacklist
 * Tags is on with Aurora in use, it {@link #take() takes} it and completes {@link #answer()} on the
 * client thread with each tagged player's tag types ("Sniper", "Possible Sniper"); untagged players
 * aren't in the map. The answer is null when the lookup failed. Nobody took it when {@link #taken()}
 * is false after posting. Only Aurora is asked.
 * <p>May change in a minor version.
 */
public final class TagsScan {
    /** The most players one scan may ask about. */
    public static final int MAX = 100;

    private final List<UUID> accounts;
    private final CompletableFuture<Map<UUID, List<String>>> answer = new CompletableFuture<>();
    private volatile boolean taken;

    public TagsScan(List<UUID> accounts) {
        if (accounts == null || accounts.isEmpty() || accounts.size() > MAX) throw new IllegalArgumentException("accounts");
        this.accounts = Collections.unmodifiableList(new ArrayList<>(accounts));
    }

    public List<UUID> accounts() { return accounts; }

    /** Whether a plugin is answering it. */
    public boolean taken() { return taken; }

    /** Called by the plugin answering it. */
    public void take() { taken = true; }

    /** Tagged players and their tag types, or null when the lookup failed. */
    public CompletableFuture<Map<UUID, List<String>>> answer() { return answer; }
}
