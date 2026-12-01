package prism.api.game;

/** A player's game mode. */
public enum GameMode {
    SURVIVAL, CREATIVE, ADVENTURE, SPECTATOR,
    /** Not known (yet). */
    UNKNOWN;

    /** From the game's own id: 0 survival, 1 creative, 2 adventure, 3 spectator. */
    public static GameMode byId(int id) {
        switch (id) {
            case 0: return SURVIVAL;
            case 1: return CREATIVE;
            case 2: return ADVENTURE;
            case 3: return SPECTATOR;
            default: return UNKNOWN;
        }
    }
}
