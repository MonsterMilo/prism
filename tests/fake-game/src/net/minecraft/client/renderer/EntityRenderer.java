package net.minecraft.client.renderer;
public class EntityRenderer {
    public boolean renderHand = true;
    public void renderWorldPass(int pass, float partialTicks, long finishTimeNano) {
        long x = finishTimeNano + pass;
        net.minecraft.client.Minecraft.drawLabels();   // entities and their name tags come before the hand
        this.renderRainSnow(partialTicks);
        depthCleared = true;   // the game clears depth before the hand
        if (this.renderHand) {
            this.renderHand(partialTicks, pass);
        }
    }
    private void renderHand(float partialTicks, int pass) { depthCleared = false; }
    protected void renderRainSnow(float partialTicks) {}
    /** True between the depth clear and the hand: a name label drawn now would show through walls. */
    public static boolean depthCleared;
}
