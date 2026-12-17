package microservices.fallback;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * Every step of a {@link FallbackChain} failed; {@link #failures()} says why,
 * step by step.
 *
 * @author Animesh Kumar Dubey
 */
public final class NoFallbackLeftException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** The key that could not be served. */
    private final String key;
    /** What went wrong at each step tried. */
    private final transient Map<FallbackSource, String> failures;

    /**
     * Creates the exception.
     *
     * @param key the key that could not be served
     * @param failures what went wrong at each step
     */
    public NoFallbackLeftException(String key, Map<FallbackSource, String> failures) {
        super("no fallback left for '" + key + "' " + failures);
        this.key = key;
        this.failures = Collections.unmodifiableMap(new EnumMap<>(failures));
    }

    /**
     * The key that could not be served.
     *
     * @return the key
     */
    public String key() {
        return key;
    }

    /**
     * What went wrong at each step, in chain order.
     *
     * @return step to reason
     */
    public Map<FallbackSource, String> failures() {
        return failures;
    }

    /**
     * The HTTP status a gateway should answer with.
     *
     * @return 503 Service Unavailable
     */
    public int httpStatus() {
        return 503;
    }
}
