package com.tutorials.architectures.db;

/**
 * A module tried to claim a schema another module owns.
 *
 * @author Animesh Kumar Dubey
 */
public final class SchemaOwnershipException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message which schema and owners
     */
    public SchemaOwnershipException(String message) {
        super(message);
    }
}
