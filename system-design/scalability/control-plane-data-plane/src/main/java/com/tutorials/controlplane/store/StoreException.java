package com.tutorials.controlplane.store;

import java.io.IOException;

/**
 * The object store did not do what it was asked for: it is down, too slow, or says no.
 *
 * @author Animesh Kumar Dubey
 */
public final class StoreException extends IOException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what happened
     */
    public StoreException(String message) {
        super(message);
    }
}
