package microservices.distributedtracing;

/**
 * Outcome of a span. A new span is {@link #UNSET} until the code decides.
 *
 * @author Animesh Kumar Dubey
 */
public enum SpanStatus {
    /** Nobody said yet. */
    UNSET,
    /** The work succeeded. */
    OK,
    /** The work failed; tracing UIs highlight these spans. */
    ERROR
}
