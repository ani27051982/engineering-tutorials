package microservices.deadletterqueue;

/**
 * What happened to one delivery.
 *
 * @author Animesh Kumar Dubey
 */
public enum Outcome {
    /** The handler succeeded; the message is gone. */
    ACKED,
    /** The handler failed; the message went back to the tail of the queue. */
    RETRIED,
    /** The handler failed on the last attempt; the message is in the dead letter queue. */
    DEAD_LETTERED
}
