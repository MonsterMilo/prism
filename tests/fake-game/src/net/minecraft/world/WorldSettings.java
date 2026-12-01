package net.minecraft.world;
public class WorldSettings {
    public enum GameType {
        NOT_SET(-1), SURVIVAL(0), CREATIVE(1), ADVENTURE(2), SPECTATOR(3);
        private final int id;
        GameType(int id) { this.id = id; }
        public int getID() { return id; }
    }
}
