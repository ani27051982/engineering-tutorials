package com.tutorials.springmvc7.resilience;

/**
 * A transient failure of the (simulated) warehouse system: worth retrying.
 *
 * @author Animesh Kumar Dubey
 */
public class WarehouseUnavailableException extends RuntimeException {

    /**
     * @param message what went wrong
     */
    public WarehouseUnavailableException(String message) {
        super(message);
    }
}
