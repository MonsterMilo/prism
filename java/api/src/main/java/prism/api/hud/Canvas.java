package prism.api.hud;

/**
 * Drawing for HUD pieces: smooth text (Prism's own font, sharp at every GUI scale and piece scale)
 * and rounded shapes. Coordinates are GUI units from the piece's top left; colours are ARGB.
 * Text supports {@code §} colour codes.
 */
public interface Canvas {
    /** Draws text with its top at {@code y}. {@code size} is the font size in GUI units (8 is about vanilla's). Returns its width. */
    float text(String text, float x, float y, float size, int color, boolean bold);

    /** Width of the text in GUI units, ignoring colour codes. */
    float textWidth(String text, float size, boolean bold);

    /** Height of one line of text at this size. */
    float lineHeight(float size);

    /** Cuts the text to fit in {@code maxWidth}, ending with "..." if it had to. */
    String fit(String text, float maxWidth, float size, boolean bold);

    void rect(float x, float y, float w, float h, int color);

    void round(float x, float y, float w, float h, float radius, int color);

    /** A rounded outline of {@code thickness} GUI units, drawn inside the box. */
    void outline(float x, float y, float w, float h, float radius, float thickness, int color);

    /** A soft shadow around a rounded box, {@code spread} units wide. */
    void shadow(float x, float y, float w, float h, float radius, float spread, int color);

    /** A rounded box filled with a left-to-right gradient. */
    void gradient(float x, float y, float w, float h, float radius, int left, int right);

    /** A line through the points ({@code xs[i]}, {@code ys[i]}), {@code thickness} units wide, with round joins (graphs). */
    void line(float[] xs, float[] ys, float thickness, int color);

    /** Fills from the line through the points down to {@code bottom}, fading from {@code top} to {@code bottomColor} (under a graph's line). */
    void area(float[] xs, float[] ys, float bottom, int topColor, int bottomColor);

    /** The theme's colours. */
    Palette palette();

    /** The size of one screen pixel in this piece's units (for hairlines). */
    float pixel();

    /** Multiplies the alpha of everything drawn after it (1 = normal). Reset after each piece. */
    void alpha(float alpha);
}
