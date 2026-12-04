package net.minecraft.scoreboard;
public class ScorePlayerTeam extends Team {
    private final String name, prefix, suffix;
    public ScorePlayerTeam(String name, String prefix, String suffix) { this.name = name; this.prefix = prefix; this.suffix = suffix; }
    public String getRegisteredName() { return name; }
    public String getColorPrefix() { return prefix; }
    public String getColorSuffix() { return suffix; }
    /** "Hidden" in a team's name hides it from everyone (for the e2e). */
    public Team.EnumVisible getNameTagVisibility() { return name.contains("Hidden") ? Team.EnumVisible.NEVER : Team.EnumVisible.ALWAYS; }
}
