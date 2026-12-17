package microservices.deadletterqueue;

/**
 * A message that used up its attempts.
 *
 * @param messageId message id
 * @param body payload, kept so the message can be redriven
 * @param reason the last error message
 * @param attempts how many deliveries were tried
 *
 * @author Animesh Kumar Dubey
 */
public record DeadLetter(String messageId, String body, String reason, int attempts) {
}
