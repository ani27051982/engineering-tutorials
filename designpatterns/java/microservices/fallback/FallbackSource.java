package microservices.fallback;

import java.util.Locale;

/**
 * Which step of a {@link FallbackChain} produced a value.
 *
 * @author Animesh Kumar Dubey
 */
public enum FallbackSource {
    /** The real call succeeded. */
    PRIMARY,
    /** The last known good value for the key. */
    CACHE,
    /** The static default. */
    DEFAULT;

    /**
     * The lower-case name used in {@code fallback.json}.
     *
     * @return {@code "primary"}, {@code "cache"} or {@code "default"}
     */
    public String value() {
        return name().toLowerCase(Locale.ROOT);
    }
}
