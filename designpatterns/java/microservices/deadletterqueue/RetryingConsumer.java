package microservices.deadletterqueue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Delivers messages to a handler with at most {@code maxAttempts} tries each; a message that keeps
 * failing moves to the {@link DeadLetterQueue} with its reason and attempt count.
 *
 * <p>A failed message goes back to the <em>tail</em> of the queue, so the messages behind a poison
 * message are processed while it waits for its next attempt.
 *
 * @author Animesh Kumar Dubey
 */
public final class RetryingConsumer {

    private final WorkQueue queue;
    private final DeadLetterQueue deadLetters;
    private final Consumer<QueueMessage> handler;
    private final int maxAttempts;
    private final List<String> acked = new ArrayList<>();

    /**
     * Creates the consumer.
     *
     * @param queue where messages come from
     * @param deadLetters where failed messages are parked
     * @param handler processes one message; a thrown {@link RuntimeException} fails it and its
     *     message becomes the reason
     * @param maxAttempts deliveries per message, at least 1
     * @throws IllegalArgumentException if {@code maxAttempts} is less than 1
     */
    public RetryingConsumer(WorkQueue queue, DeadLetterQueue deadLetters, Consumer<QueueMessage> handler,
            int maxAttempts) {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be at least 1");
        }
        this.queue = queue;
        this.deadLetters = deadLetters;
        this.handler = handler;
        this.maxAttempts = maxAttempts;
    }

    /**
     * Delivers the head message once.
     *
     * @return what happened, or empty if the queue was empty
     */
    public Optional<Delivery> processNext() {
        Optional<QueueMessage> head = queue.take();
        if (head.isEmpty()) {
            return Optional.empty();
        }
        QueueMessage message = head.get().nextAttempt();
        try {
            handler.accept(message);
        } catch (RuntimeException e) {
            if (message.attempts() >= maxAttempts) {
                deadLetters.add(new DeadLetter(message.messageId(), message.body(), e.getMessage(), message.attempts()));
                return Optional.of(new Delivery(message.messageId(), Outcome.DEAD_LETTERED, message.attempts()));
            }
            queue.requeue(message); // the tail, not the head: later messages keep flowing
            return Optional.of(new Delivery(message.messageId(), Outcome.RETRIED, message.attempts()));
        }
        acked.add(message.messageId());
        return Optional.of(new Delivery(message.messageId(), Outcome.ACKED, message.attempts()));
    }

    /**
     * Processes until the queue is empty. Always terminates: each message is acked or
     * dead-lettered within {@code maxAttempts} deliveries.
     *
     * @return every delivery, in order
     */
    public List<Delivery> drain() {
        List<Delivery> deliveries = new ArrayList<>();
        for (Optional<Delivery> d = processNext(); d.isPresent(); d = processNext()) {
            deliveries.add(d.get());
        }
        return deliveries;
    }

    /**
     * Ids of successfully processed messages, in processing order.
     *
     * @return a copy
     */
    public List<String> acked() {
        return List.copyOf(acked);
    }
}
