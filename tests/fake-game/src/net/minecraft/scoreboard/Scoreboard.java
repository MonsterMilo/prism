package net.minecraft.scoreboard;
import java.util.*;
public class Scoreboard {
    public ScoreObjective sidebar;
    public final Map<String, Integer> scores = new HashMap<>();
    public final Map<String, ScorePlayerTeam> teams = new HashMap<>();
    /** The tab list's objective (Hypixel shows health there), and its values. */
    public ScoreObjective tab;
    public final Map<String, Integer> tabScores = new HashMap<>();
    /** The objective under players' names (a server's hearts), and its values. */
    public ScoreObjective below;
    public final Map<String, Integer> belowScores = new HashMap<>();
    public ScoreObjective getObjectiveInDisplaySlot(int slot) { return slot == 1 ? sidebar : slot == 2 ? below : null; }
    /** Lowest score first, like the game. */
    public Collection<Score> getSortedScores(ScoreObjective o) {
        List<Score> out = new ArrayList<>();
        for (Map.Entry<String, Integer> e : (o != null && o == below ? belowScores : scores).entrySet()) out.add(new Score(e.getKey(), e.getValue()));
        out.sort(Comparator.comparingInt(Score::getScorePoints));
        return out;
    }
    public ScorePlayerTeam getPlayersTeam(String name) { return teams.get(name); }
    public Score getValueFromObjective(String name, ScoreObjective o) {
        return new Score(name, (o != null && o == tab ? tabScores : scores).getOrDefault(name, 0));
    }
}
