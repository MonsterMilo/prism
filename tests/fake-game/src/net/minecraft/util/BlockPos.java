package net.minecraft.util;
public class BlockPos {
    public final int x, y, z;
    public BlockPos(int x, int y, int z) { this.x = x; this.y = y; this.z = z; }
    @Override public boolean equals(Object o) { return o instanceof BlockPos && ((BlockPos) o).x == x && ((BlockPos) o).y == y && ((BlockPos) o).z == z; }
    @Override public int hashCode() { return (x * 31 + y) * 31 + z; }
}
