package com.tutorials.architectures.tracing;

/**
 * One finished span.
 *
 * @param traceId        the trace
 * @param spanId         this span
 * @param parentId       the parent span, or null for the root
 * @param service        which process recorded it ({@code monolith}, {@code gateway}, {@code orders}, ...)
 * @param kind           {@code server} (a request received) or {@code client} (an RPC made)
 * @param name           for example {@code POST /reservations}
 * @param startMicros    start time
 * @param durationMicros duration
 * @param status         HTTP status, or 0 when no answer came (timeout, connection refused)
 * @author Animesh Kumar Dubey
 */
public record Span(String traceId, String spanId, String parentId, String service, String kind, String name,
                   long startMicros, long durationMicros, int status) {
}
