package net.minecraft.client.renderer.entity;
/** Where the camera is and which Render draws an entity. */
public class RenderManager {
    public double viewerPosX, viewerPosY, viewerPosZ;
    public float playerViewX, playerViewY;
    private final Render render;
    public RenderManager(Render render) { this.render = render; }
    public Render getEntityRenderObject(net.minecraft.entity.Entity entity) { return render; }

    /** Test helper: the hitbox the game draws for an entity with F3+B. */
    public void testHitbox(net.minecraft.entity.Entity e) {
        renderDebugBoundingBox(e, e.posX - viewerPosX, e.posY - viewerPosY, e.posZ - viewerPosZ, 0f, 0.5f);
    }

    /** Like 1.8.9: the white box, then (for living things) the red line at eye height. */
    private void renderDebugBoundingBox(net.minecraft.entity.Entity e, double x, double y, double z, float yaw, float partialTicks) {
        net.minecraft.client.renderer.RenderGlobal.drawOutlinedBoundingBox(new net.minecraft.util.AxisAlignedBB(x - 0.3, y, z - 0.3, x + 0.3, y + 1.8, z + 0.3), 255, 255, 255, 255);
        net.minecraft.client.renderer.RenderGlobal.drawOutlinedBoundingBox(new net.minecraft.util.AxisAlignedBB(x - 0.3, y + 1.6, z - 0.3, x + 0.3, y + 1.62, z + 0.3), 255, 0, 0, 255);
    }
}
