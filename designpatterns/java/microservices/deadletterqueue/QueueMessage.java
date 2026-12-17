package microservices.deadletterqueue;

/**
 * A message in the work queue.
 *
 * @param messageId message id
 * @param body payload
 * @param attempts deliveries so far; the handler sees the current, 1-based attempt
 *
 * @author Animesh Kumar Dubey
 */
public record QueueMessage(String messageId, String body, int attempts) {

    /**
     * The same message counted as delivered once more.
     *
     * @return a copy with {@code attempts + 1}
     */
    public QueueMessage nextAttempt() {
        return new QueueMessage(messageId, body, attempts + 1);
    }
}
