package microservices.idempotentconsumer;

/**
 * The side effect of a message, written through a transaction.
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface MessageHandler {

    /**
     * Handles a message.
     *
     * @param message the message
     * @param tx where to write; nothing written here survives if this method throws
     * @throws RuntimeException to fail the message
     */
    void handle(Message message, ConsumerTransaction tx);
}
