package microservices.correlationid;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Per-request state: the correlation id plus helpers that carry it into log lines and downstream
 * requests. Java services often keep it in a {@code ThreadLocal} or {@code ScopedValue} instead;
 * this lesson passes it explicitly, which is easier to follow and to test.
 *
 * @author Animesh Kumar Dubey
 */
public final class RequestContext {

    private static final Set<String> LEVELS = Set.of("DEBUG", "INFO", "WARN", "ERROR");

    /** Receives one log line's level, message and fields (correlation id included). */
    @FunctionalInterface
    interface LineWriter {
        void write(String level, String message, Map<String, String> fields);
    }

    private final String correlationId;
    private final String service;
    private final LineWriter writer;

    RequestContext(String correlationId, String service, LineWriter writer) {
        this.correlationId = correlationId;
        this.service = service;
        this.writer = writer;
    }

    /**
     * The id of this request.
     *
     * @return the correlation id
     */
    public String correlationId() {
        return correlationId;
    }

    /**
     * The service handling the request.
     *
     * @return the service name
     */
    public String service() {
        return service;
    }

    /**
     * Writes one line that always includes {@code correlation_id}. A {@code correlation_id} in
     * {@code fields} is overwritten: the context is the single source of truth, so a stale id cannot
     * leak into the logs.
     *
     * @param level DEBUG, INFO, WARN or ERROR (any case)
     * @param message the message
     * @param fields extra fields
     * @throws IllegalArgumentException for any other level
     */
    public void log(String level, String message, Map<String, String> fields) {
        String upper = level.toUpperCase(Locale.ROOT);
        if (!LEVELS.contains(upper)) {
            throw new IllegalArgumentException("unknown log level " + level);
        }
        Map<String, String> all = new HashMap<>(fields);
        all.put("correlation_id", correlationId);
        writer.write(upper, message, all);
    }

    /**
     * Writes one line without extra fields.
     *
     * @param level DEBUG, INFO, WARN or ERROR
     * @param message the message
     */
    public void log(String level, String message) {
        log(level, message, Map.of());
    }

    /**
     * A copy of {@code request} that carries this context's id.
     *
     * @param request the downstream request
     * @return the request with {@code X-Correlation-ID} set
     */
    public Request outgoing(Request request) {
        return request.withHeader(CorrelationId.CORRELATION_HEADER, correlationId);
    }

    /**
     * Calls another (usually wrapped) service with the id attached.
     *
     * @param downstream the service
     * @param request the request
     * @return its response
     */
    public Response call(Handler downstream, Request request) {
        return downstream.handle(outgoing(request));
    }
}
