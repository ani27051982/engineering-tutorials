package microservices.distributedtracing;

/**
 * The part of a span that crosses process boundaries: what the {@code traceparent} header carries.
 *
 * @param traceId 32 lower-case hex characters shared by every span of one request
 * @param spanId 16 lower-case hex characters identifying one span
 * @param sampled whether spans of this trace are recorded (exported to the collector)
 *
 * @author Animesh Kumar Dubey
 */
public record SpanContext(String traceId, String spanId, boolean sampled) {
}
