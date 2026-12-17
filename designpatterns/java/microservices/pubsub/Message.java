package microservices.pubsub;

/**
 * A delivered message.
 *
 * @param id broker-wide id ({@code m1}, {@code m2}, ...)
 * @param topic the topic it was published to
 * @param payload message body
 * @param attempt 1 on the first delivery, 2 on the first redelivery, ...
 *
 * @author Animesh Kumar Dubey
 */
public record Message(String id, String topic, String payload, int attempt) {
}
