package com.tutorials.outbox.store;

/**
 * An optimistic concurrency check failed at commit: another transaction changed the row
 * since this one read it. The caller re-reads and retries (or reports a conflict); the
 * alternative, a blind overwrite, is a lost update.
 *
 * @author Animesh Kumar Dubey
 */
public class ConflictException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message which row and which versions
     */
    public ConflictException(String message) {
        super(message);
    }
}
