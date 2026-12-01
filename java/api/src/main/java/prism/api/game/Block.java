package prism.api.game;

/** A block in the world, as it was when read. */
public interface Block {
    /** The block's id, e.g. {@code "minecraft:bed"}; {@code "minecraft:air"} when empty or not loaded. */
    String id();

    /** The variant or facing value (e.g. the colour of wool). */
    int damage();

    int x();

    int y();

    int z();
}
