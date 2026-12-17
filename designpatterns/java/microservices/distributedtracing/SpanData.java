package microservices.distributedtracing;

import java.util.Map;
import java.util.TreeMap;

/**
 * An immutable, finished span: what a collector stores and what a trace tree is built from.
 *
 * @param traceId the trace this span belongs to
 * @param spanId this span's id
 * @param parentId the parent span's id, or {@code null} for a root span
 * @param name operation name, e.g. {@code GET /checkout}
 * @param service the service that did the work
 * @param startMs start time in milliseconds
 * @param endMs end time in milliseconds
 * @param status the outcome
 * @param attributes key/value annotations, sorted by key (copied)
 *
 * @author Animesh Kumar Dubey
 */
public record SpanData(String traceId, String spanId, String parentId, String name, String service, long startMs,
        long endMs, SpanStatus status, Map<String, String> attributes) {

    /**
     * Copies the attributes into an unmodifiable sorted map.
     *
     * @param traceId the trace this span belongs to
     * @param spanId this span's id
     * @param parentId the parent span's id, or {@code null} for a root span
     * @param name operation name
     * @param service the service that did the work
     * @param startMs start time in milliseconds
     * @param endMs end time in milliseconds
     * @param status the outcome
     * @param attributes key/value annotations
     */
    public SpanData {
        attributes = java.util.Collections.unmodifiableMap(new TreeMap<>(attributes));
    }

    /**
     * Convenience constructor for a span without attributes.
     *
     * @param traceId the trace this span belongs to
     * @param spanId this span's id
     * @param parentId the parent span's id, or {@code null} for a root span
     * @param name operation name
     * @param service the service that did the work
     * @param startMs start time in milliseconds
     * @param endMs end time in milliseconds
     * @param status the outcome
     */
    public SpanData(String traceId, String spanId, String parentId, String name, String service, long startMs,
            long endMs, SpanStatus status) {
        this(traceId, spanId, parentId, name, service, startMs, endMs, status, Map.of());
    }

    /**
     * End minus start.
     *
     * @return the duration in milliseconds
     */
    public long durationMs() {
        return endMs - startMs;
    }
}
