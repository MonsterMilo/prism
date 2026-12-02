package prism.api.source;

/** A source's answer. */
public interface Reply {
    /** The HTTP status, or 0 when nothing was asked or no answer came (see {@link #error()}). */
    int status();

    /** Status 200 to 299. */
    default boolean ok() { return status() >= 200 && status() < 300; }

    /** The body as text ("" if none). */
    String body();

    /** A response header, or null. */
    String header(String name);

    /** Why there's no answer ("turned off", "no key", "rate limited", "timed out"...), or "" when there is one. */
    String error();
}
