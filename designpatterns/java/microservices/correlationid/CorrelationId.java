package microservices.correlationid;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * The correlation id header, its validation rule and a deterministic id
 * generator.
 *
 * @author Animesh Kumar Dubey
 */
public final class CorrelationId {

    /** The header that carries the id between services (looked up case-insensitively). */
    public static final String CORRELATION_HEADER = "X-Correlation-ID";

    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    private CorrelationId() {
    }

    /**
     * Whether an incoming id may be reused: 1 to 64 characters, each a letter, digit, {@code .},
     * {@code _} or {@code -}. Anything else is replaced, because copying client-controlled text into
     * headers and logs invites header and log injection (think CR/LF).
     *
     * @param value the header value, may be null
     * @return true when valid
     */
    public static boolean isValidCorrelationId(String value) {
        return value != null && VALID.matcher(value).matches();
    }

    /**
     * Deterministic generator: {@code prefix1}, {@code prefix2}, ... (use UUIDs in production).
     *
     * @param prefix text before the counter
     * @return the generator
     */
    public static Supplier<String> sequentialIds(String prefix) {
        AtomicLong counter = new AtomicLong();
        return () -> prefix + counter.incrementAndGet();
    }
}
