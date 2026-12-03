package prism.api.nicks;

import java.util.UUID;

/**
 * A nicked player was found to be someone. Posted on the client thread by the built-in Nicks
 * plugin once the real account is known, so other plugins can show that player's stats or tags
 * on the nick's row ({@link #nick()} is the UUID the nick has in the tab list).
 */
public final class NickNamedEvent {
    private final UUID nick, account;
    private final String nickName, realName;

    public NickNamedEvent(UUID nick, String nickName, UUID account, String realName) {
        this.nick = nick;
        this.nickName = nickName;
        this.account = account;
        this.realName = realName;
    }

    /** The nick's UUID in the tab list. */
    public UUID nick() { return nick; }

    public String nickName() { return nickName; }

    /** The real player's account. */
    public UUID account() { return account; }

    public String realName() { return realName; }
}
