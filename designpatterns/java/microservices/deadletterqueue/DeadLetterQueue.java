package microservices.deadletterqueue;

import java.util.ArrayList;
import java.util.List;

/**
 * Messages that failed {@code maxAttempts} times, in the order they were
 * parked.
 *
 * @author Animesh Kumar Dubey
 */
public final class DeadLetterQueue {

    private final List<DeadLetter> entries = new ArrayList<>();

    /** Creates an empty dead letter queue. */
    public DeadLetterQueue() {
        // empty
    }

    /**
     * Parks a dead letter.
     *
     * @param letter the dead letter
     */
    public void add(DeadLetter letter) {
        entries.add(letter);
    }

    /**
     * The dead letters, oldest first.
     *
     * @return a copy
     */
    public List<DeadLetter> entries() {
        return List.copyOf(entries);
    }

    /**
     * Number of dead letters.
     *
     * @return size
     */
    public int size() {
        return entries.size();
    }

    /**
     * Moves every dead letter back to a work queue with a fresh attempt budget. Call it after the
     * cause is fixed; otherwise the messages simply die again.
     *
     * @param into the work queue
     * @return how many messages were moved
     */
    public int redrive(WorkQueue into) {
        int count = entries.size();
        for (DeadLetter letter : entries) {
            into.requeue(new QueueMessage(letter.messageId(), letter.body(), 0));
        }
        entries.clear();
        return count;
    }
}
