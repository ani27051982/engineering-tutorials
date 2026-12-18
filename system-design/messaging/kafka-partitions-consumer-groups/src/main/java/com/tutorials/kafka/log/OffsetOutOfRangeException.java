package com.tutorials.kafka.log;

/**
 * A fetch asked for an offset the log no longer (or does not yet) have: below the log start
 * offset after retention deleted it, or past the log end. The consumer's
 * {@code auto.offset.reset} decides what happens next (earliest, latest or fail).
 *
 * @author Animesh Kumar Dubey
 */
public final class OffsetOutOfRangeException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Offset that was asked for. */
    private final long requested;
    /** First offset still in the log. */
    private final long logStart;
    /** Next offset to be written. */
    private final long logEnd;

    /**
     * @param requested offset asked for
     * @param logStart  first offset still in the log
     * @param logEnd    next offset to be written
     */
    public OffsetOutOfRangeException(long requested, long logStart, long logEnd) {
        super("offset " + requested + " is out of range [" + logStart + ", " + logEnd + "]");
        this.requested = requested;
        this.logStart = logStart;
        this.logEnd = logEnd;
    }

    /** @return offset that was asked for */
    public long requested() {
        return requested;
    }

    /** @return first offset still in the log */
    public long logStart() {
        return logStart;
    }

    /** @return next offset to be written */
    public long logEnd() {
        return logEnd;
    }
}
