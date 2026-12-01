package net.minecraft.scoreboard;
public class ScorePlayerTeam {
    private final String name, prefix, suffix;
    public ScorePlayerTeam(String name, String prefix, String suffix) { this.name = name; this.prefix = prefix; this.suffix = suffix; }
    public String getRegisteredName() { return name; }
    public String getColorPrefix() { return prefix; }
    public String getColorSuffix() { return suffix; }
}
