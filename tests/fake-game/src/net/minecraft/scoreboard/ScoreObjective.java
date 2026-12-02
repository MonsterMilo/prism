package net.minecraft.scoreboard;
public class ScoreObjective {
    private final String displayName;
    public ScoreObjective(String displayName) { this.displayName = displayName; }
    public String getDisplayName() { return displayName; }
    public IScoreObjectiveCriteria.EnumRenderType getRenderType() { return IScoreObjectiveCriteria.EnumRenderType.INTEGER; }
}
