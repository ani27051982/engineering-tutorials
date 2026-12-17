package com.tutorials.messagequeue.log;

/**
 * A read asked for an offset the partition does not hold: either deleted by retention
 * (below the log start offset) or not written yet (beyond the log end offset).
 *
 * @author Animesh Kumar Dubey
 */
public final class OffsetOutOfRangeException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final long requested;
    private final long logStartOffset;
    private final long logEndOffset;

    /**
     * Creates the exception.
     *
     * @param requested      the offset that was asked for
     * @param logStartOffset first offset still stored
     * @param logEndOffset   offset the next record will get
     */
    public OffsetOutOfRangeException(long requested, long logStartOffset, long logEndOffset) {
        super("offset " + requested + " is outside [" + logStartOffset + ", " + logEndOffset + "]");
        this.requested = requested;
        this.logStartOffset = logStartOffset;
        this.logEndOffset = logEndOffset;
    }

    /** @return the offset that was asked for */
    public long requested() {
        return requested;
    }

    /** @return first offset still stored */
    public long logStartOffset() {
        return logStartOffset;
    }

    /** @return offset the next record will get */
    public long logEndOffset() {
        return logEndOffset;
    }
}
