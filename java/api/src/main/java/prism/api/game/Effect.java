package prism.api.game;

/** A potion effect on you, as it was when read. */
public final class Effect {
    private final String id;
    private final int amplifier, ticks;

    public Effect(String id, int amplifier, int ticks) {
        this.id = id;
        this.amplifier = amplifier;
        this.ticks = ticks;
    }

    /**
     * Its name, e.g. {@code "speed"}, {@code "jump_boost"}, {@code "invisibility"},
     * {@code "mining_fatigue"}, {@code "regeneration"}; {@code "effect_<n>"} for one Prism doesn't name.
     */
    public String id() { return id; }

    /** 0 for level I, 1 for level II... */
    public int amplifier() { return amplifier; }

    /** Game ticks left (20 a second). */
    public int ticks() { return ticks; }

    /** Whole seconds left, rounded up. */
    public int seconds() { return (ticks + 19) / 20; }

    @Override
    public String toString() { return id + " " + (amplifier + 1) + " " + seconds() + "s"; }
}
