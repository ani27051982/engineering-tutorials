package microservices.eventsourcing;

/**
 * An append's expected version did not match the stream's current version.
 *
 * @author Animesh Kumar Dubey
 */
public final class ConcurrencyConflictException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String streamId;
    private final long expected;
    private final long actual;

    /**
     * Creates the exception.
     *
     * @param streamId the stream
     * @param expected the version the writer based its decision on
     * @param actual the stream's version at the time of the append
     */
    public ConcurrencyConflictException(String streamId, long expected, long actual) {
        super("stream " + streamId + ": expected version " + expected + ", actual " + actual);
        this.streamId = streamId;
        this.expected = expected;
        this.actual = actual;
    }

    /**
     * The stream.
     *
     * @return stream id
     */
    public String streamId() {
        return streamId;
    }

    /**
     * The version the writer expected.
     *
     * @return expected version
     */
    public long expected() {
        return expected;
    }

    /**
     * The version the stream had.
     *
     * @return actual version
     */
    public long actual() {
        return actual;
    }
}
