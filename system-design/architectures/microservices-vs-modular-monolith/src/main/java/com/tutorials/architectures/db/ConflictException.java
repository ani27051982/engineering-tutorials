package com.tutorials.architectures.db;

/**
 * A transaction read a row that another transaction changed before it committed
 * (optimistic concurrency control). Retry the whole unit of work.
 *
 * @author Animesh Kumar Dubey
 */
public final class ConflictException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message which row and versions
     */
    public ConflictException(String message) {
        super(message);
    }
}
