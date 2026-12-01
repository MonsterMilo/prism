package net.minecraft.block;
public class Block {
    public static final net.minecraft.util.RegistryNamespaced blockRegistry = new net.minecraft.util.RegistryNamespaced();
    public static final Block AIR = new Block("air");
    final String id;
    public Block(String id) { this.id = id; }
    /** A state of this block with a meta value. */
    public net.minecraft.block.state.IBlockState state(int meta) { return new State(this, meta); }
    public int getMetaFromState(net.minecraft.block.state.IBlockState s) { return ((State) s).meta; }
    static final class State implements net.minecraft.block.state.IBlockState {
        final Block block; final int meta;
        State(Block block, int meta) { this.block = block; this.meta = meta; }
        public Block getBlock() { return block; }
    }
}
