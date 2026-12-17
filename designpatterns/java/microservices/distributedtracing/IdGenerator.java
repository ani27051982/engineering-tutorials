package microservices.distributedtracing;

/** Source of trace and span ids: random in production, sequential in tests. */
public interface IdGenerator {

    /**
     * Returns a new trace id.
     *
     * @return 32 lower-case hex characters, not all zero
     */
    String nextTraceId();

    /**
     * Returns a new span id.
     *
     * @return 16 lower-case hex characters, not all zero
     */
    String nextSpanId();
}
