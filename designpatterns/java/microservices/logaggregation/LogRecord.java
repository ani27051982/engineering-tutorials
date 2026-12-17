package microservices.logaggregation;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

/**
 * The one shape every log line is parsed into, whatever format the service wrote.
 *
 * @param timestampMs milliseconds
 * @param service the service the line came from
 * @param level severity
 * @param message the {@code msg} value
 * @param fields every other key, values as strings (copied, sorted by key)
 *
 * @author Animesh Kumar Dubey
 */
public record LogRecord(long timestampMs, String service, LogLevel level, String message,
        Map<String, String> fields) {

    /**
     * Copies the fields.
     *
     * @param timestampMs milliseconds
     * @param service the service the line came from
     * @param level severity
     * @param message the message
     * @param fields extra fields
     */
    public LogRecord {
        fields = Collections.unmodifiableMap(new TreeMap<>(fields));
    }
}
