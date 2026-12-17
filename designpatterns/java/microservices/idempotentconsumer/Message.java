package microservices.idempotentconsumer;

/**
 * A delivered message.
 *
 * @param messageId id chosen by the sender; the same message redelivered has the same id
 * @param body payload
 *
 * @author Animesh Kumar Dubey
 */
public record Message(String messageId, String body) {
}
