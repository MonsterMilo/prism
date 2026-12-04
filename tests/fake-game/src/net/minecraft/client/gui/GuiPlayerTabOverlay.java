package net.minecraft.client.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.network.NetworkPlayerInfo;

/** The tab list: prints what it draws, so tests can tell the game's from Prism's. */
public class GuiPlayerTabOverlay extends Gui {
    private static final com.google.common.collect.Ordering<NetworkPlayerInfo> field_175252_a =
            new com.google.common.collect.Ordering<NetworkPlayerInfo>() {
                public int compare(NetworkPlayerInfo a, NetworkPlayerInfo b) {
                    return a.getGameProfile().getName().compareTo(b.getGameProfile().getName());
                }
            };
    private final Minecraft mc;
    private net.minecraft.util.IChatComponent footer;
    private net.minecraft.util.IChatComponent header = new net.minecraft.util.ChatComponentText("Fake Server");

    public GuiPlayerTabOverlay(Minecraft mc) { this.mc = mc; }

    public void setFooter(net.minecraft.util.IChatComponent footer) { this.footer = footer; }

    public void setHeader(net.minecraft.util.IChatComponent header) { this.header = header; }

    public String getPlayerName(NetworkPlayerInfo info) { return info.getGameProfile().getName(); }

    public void renderPlayerlist(int width, net.minecraft.scoreboard.Scoreboard scoreboard, net.minecraft.scoreboard.ScoreObjective objective) {
        System.out.println("GAME TAB vanilla");
    }

    protected void drawPing(int width, int x, int y, NetworkPlayerInfo info) {
        System.out.println("GAME TAB ping " + info.getGameProfile().getName() + " at " + x + "," + y + " width " + width);
    }

    private void drawScoreboardValues(net.minecraft.scoreboard.ScoreObjective o, int y, String name, int from, int to, NetworkPlayerInfo info) {}
}
