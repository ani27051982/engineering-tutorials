package com.tutorials.eventsourcing.store;

/**
 * An append was rejected because the stream changed since the caller read it.
 *
 * <p>This is optimistic concurrency: nobody holds a lock while deciding; instead
 * the writer states which version it based its decision on, and the store refuses
 * the write if that is no longer the current version. The caller reloads and
 * decides again (or reports a conflict to its client).
 *
 * @author Animesh Kumar Dubey
 */
public final class ConcurrencyException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String streamId;
    private final long expectedVersion;
    private final long actualVersion;

    /**
     * Creates the exception.
     *
     * @param streamId        the stream that was written
     * @param expectedVersion the version the writer expected
     * @param actualVersion   the version the stream actually had
     */
    public ConcurrencyException(String streamId, long expectedVersion, long actualVersion) {
        super("stream " + streamId + ": expected version " + expectedVersion + " but was " + actualVersion);
        this.streamId = streamId;
        this.expectedVersion = expectedVersion;
        this.actualVersion = actualVersion;
    }

    /** @return the stream that was written */
    public String streamId() {
        return streamId;
    }

    /** @return the version the writer expected */
    public long expectedVersion() {
        return expectedVersion;
    }

    /** @return the version the stream actually had */
    public long actualVersion() {
        return actualVersion;
    }
}
