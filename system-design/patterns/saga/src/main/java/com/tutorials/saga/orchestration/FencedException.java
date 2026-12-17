package com.tutorials.saga.orchestration;

/**
 * A write to the saga log carried an older fencing token than one already seen for the
 * partition: the writer has lost its lease (it was paused, partitioned or slow) and another
 * instance owns the partition now.
 *
 * @author Animesh Kumar Dubey
 */
public final class FencedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * @param message which write and which tokens
     */
    public FencedException(String message) {
        super(message);
    }
}
