package microservices.deadletterqueue;

/**
 * The result of {@link RetryingConsumer#processNext()}.
 *
 * @param messageId message id
 * @param outcome what happened
 * @param attempt which delivery this was, 1-based
 *
 * @author Animesh Kumar Dubey
 */
public record Delivery(String messageId, Outcome outcome, int attempt) {
}
