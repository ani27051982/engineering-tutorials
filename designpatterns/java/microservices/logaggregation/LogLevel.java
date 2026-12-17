package microservices.logaggregation;

import java.util.Locale;

/**
 * Severity, in increasing order, so {@code compareTo} answers "at least WARN?".
 *
 * @author Animesh Kumar Dubey
 */
public enum LogLevel {
    /** Diagnostic detail. */
    DEBUG,
    /** Normal events. */
    INFO,
    /** Something unexpected that the service handled. */
    WARN,
    /** A failed operation. */
    ERROR;

    /**
     * Case-insensitive lookup.
     *
     * @param text e.g. {@code "warn"}
     * @return the level
     * @throws IllegalArgumentException for anything else, e.g. {@code "warning"} or {@code "TRACE"}
     */
    public static LogLevel parse(String text) {
        return valueOf(text.toUpperCase(Locale.ROOT));
    }
}
