package microservices.bulkhead;

/**
 * What {@link Bulkhead#acquire(String)} did with a call.
 *
 * @author Animesh Kumar Dubey
 */
public enum Admission {
    /** The call holds a slot and may run now. */
    ACTIVE,
    /** Every slot is busy; the call waits in the FIFO queue. */
    QUEUED,
    /** Slots and queue are full; the call is turned away (and counted). */
    REJECTED;

    /**
     * The lower-case name used in {@code bulkhead.json}.
     *
     * @return {@code "active"}, {@code "queued"} or {@code "rejected"}
     */
    public String value() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
