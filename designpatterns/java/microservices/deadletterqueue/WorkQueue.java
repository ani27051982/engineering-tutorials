package microservices.deadletterqueue;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;

/**
 * A FIFO of messages waiting to be processed.
 *
 * @author Animesh Kumar Dubey
 */
public final class WorkQueue {

    private final Deque<QueueMessage> messages = new ArrayDeque<>();

    /** Creates an empty queue. */
    public WorkQueue() {
        // empty
    }

    /**
     * Adds a message at the tail. The same id may be published twice (at-least-once delivery).
     *
     * @param messageId message id
     * @param body payload
     */
    public void publish(String messageId, String body) {
        messages.addLast(new QueueMessage(messageId, body, 0));
    }

    /**
     * Number of messages waiting.
     *
     * @return queue depth
     */
    public int depth() {
        return messages.size();
    }

    /**
     * Removes the head.
     *
     * @return the head, or empty if the queue is empty
     */
    public Optional<QueueMessage> take() {
        return Optional.ofNullable(messages.pollFirst());
    }

    /**
     * Puts a message back at the tail, keeping its attempt count.
     *
     * @param message the message
     */
    public void requeue(QueueMessage message) {
        messages.addLast(message);
    }
}
