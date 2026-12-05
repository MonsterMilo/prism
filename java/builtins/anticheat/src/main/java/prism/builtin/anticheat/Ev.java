package prism.builtin.anticheat;

/**
 * One thing the server told us, for {@link Engine#feed}. Only the fields its type uses are set;
 * nullable ones are "not sent" when null.
 */
final class Ev {
    int id;
    String uuid, name;
    double x, y, z, dx, dy, dz;
    Double yaw, pitch;
    Boolean onGround;
    Integer item;
    Double vx, vy, vz;
    Integer flags;
    Boolean only0;
    int slot;
    Integer itemId;
    int meta;
    int speedAmp;
    int effectId, duration;
    int mode;
    int stage;
    int state;
    int type;
    int[] ids;
    /** multi: chunk and {horizontalPos, y, blockId} per change. */
    int chunkX, chunkZ;
    int[][] records;
    /** chunk / bulk */
    boolean groundUp, sky;
    int bitMap;
    int[] xs, zs, bitMaps;
    byte[] data;
    byte[][] columns;
}
