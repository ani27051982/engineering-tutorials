package com.tutorials.eventsourcing.subscription;

/**
 * Thrown by a handler that could not even try an event because something it needs, for
 * example the read model's database, is down.
 *
 * <p>The event is not at fault, so {@link CatchUpSubscription} neither counts this as a
 * failure of the event nor parks it: it waits and tries the same event on every later poll.
 * Without the difference, three quick connection errors would park one healthy event after
 * the other for as long as the outage lasts.
 *
 * @author Animesh Kumar Dubey
 */
public final class HandlerUnavailableException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what is down
     * @param cause   the original error, or null
     */
    public HandlerUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
