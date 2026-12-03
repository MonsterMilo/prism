package net.minecraft.client.renderer.entity;

/** Draws entities: here only the labels above them, printed so tests can see them. */
public class Render {
    protected void renderLivingLabel(net.minecraft.entity.Entity entity, String text, double x, double y, double z, int max) {
        if (!net.minecraft.client.Minecraft.watching()) return;
        System.out.println("GAME LABEL " + text + " at y=" + String.format(java.util.Locale.ROOT, "%.2f", y)
                + (net.minecraft.client.renderer.EntityRenderer.depthCleared ? " (bright through walls)" : ""));
    }

    /** A client that draws names its own way (as Lunar does): no renderLivingLabel. */
    public void renderOwnName(net.minecraft.entity.Entity entity) {
        System.out.println("GAME OWN NAME " + entity.getDisplayName().getFormattedText());
    }

    /** Like RendererLivingEntity.renderName for a player: the name tag. */
    public void renderName(net.minecraft.entity.Entity entity, double x, double y, double z) {
        renderLivingLabel(entity, entity.getDisplayName().getFormattedText(), x, y, z, 64);
    }
}
