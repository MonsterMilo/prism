package prism.api.hypixel;

import java.util.Collections;
import java.util.Map;
import java.util.UUID;

/** Your Hypixel party, as its Mod API says. */
public final class Party {
    public enum Role { LEADER, MOD, MEMBER }

    private final boolean inParty;
    private final Map<UUID, Role> members;

    public Party(boolean inParty, Map<UUID, Role> members) {
        this.inParty = inParty;
        this.members = Collections.unmodifiableMap(members);
    }

    public boolean inParty() { return inParty; }

    /** Everyone in it (you too) and their role; empty when you're not in a party. */
    public Map<UUID, Role> members() { return members; }

    /** The leader, or null. */
    public UUID leader() {
        for (Map.Entry<UUID, Role> e : members.entrySet()) if (e.getValue() == Role.LEADER) return e.getKey();
        return null;
    }
}
