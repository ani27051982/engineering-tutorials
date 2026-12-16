package microservices.outbox;

/** Simulated storage failure (disk full, constraint violation, lost connection). */
public final class StoreWriteException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what failed
     */
    public StoreWriteException(String message) {
        super(message);
    }
}
