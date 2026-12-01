package net.minecraft.scoreboard;
public class Score {
    private final String name; private final int points;
    public Score(String name, int points) { this.name = name; this.points = points; }
    public String getPlayerName() { return name; }
    public int getScorePoints() { return points; }
}
