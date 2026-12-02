package net.minecraft.client.renderer.entity;
/** Where the camera is and which Render draws an entity. */
public class RenderManager {
    public double viewerPosX, viewerPosY, viewerPosZ;
    private final Render render;
    public RenderManager(Render render) { this.render = render; }
    public Render getEntityRenderObject(net.minecraft.entity.Entity entity) { return render; }
}
