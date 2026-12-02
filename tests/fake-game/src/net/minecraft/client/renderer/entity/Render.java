package net.minecraft.client.renderer.entity;

/** Draws entities: here only the labels above them, printed so tests can see them. */
public class Render {
    protected void renderLivingLabel(net.minecraft.entity.Entity entity, String text, double x, double y, double z, int max) {
        System.out.println("GAME LABEL " + text + " at y=" + String.format(java.util.Locale.ROOT, "%.2f", y));
    }

    /** Like RendererLivingEntity.renderName for a player: the name tag. */
    public void renderName(net.minecraft.entity.Entity entity, double x, double y, double z) {
        renderLivingLabel(entity, entity.getDisplayName().getFormattedText(), x, y, z, 64);
    }
}
