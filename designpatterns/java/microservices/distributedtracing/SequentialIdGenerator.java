package microservices.distributedtracing;

/**
 * Deterministic ids: trace ids 1, 2, ... as 32 hex digits and span ids 1, 2, ... as 16 hex digits,
 * from two independent counters. Starting at 1 matters: an all-zero id is invalid in
 * {@code traceparent}.
 *
 * @author Animesh Kumar Dubey
 */
public final class SequentialIdGenerator implements IdGenerator {

    private long traces;
    private long spans;

    /** Creates a generator whose first trace id and first span id are both 1. */
    public SequentialIdGenerator() {
    }

    @Override
    public synchronized String nextTraceId() {
        traces++;
        return "%032x".formatted(traces);
    }

    @Override
    public synchronized String nextSpanId() {
        spans++;
        return "%016x".formatted(spans);
    }
}
