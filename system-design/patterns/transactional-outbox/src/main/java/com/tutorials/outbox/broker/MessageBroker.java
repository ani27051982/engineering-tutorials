package com.tutorials.outbox.broker;

import com.tutorials.outbox.support.Hashing;
import com.tutorials.outbox.support.TimeSource;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * An in-memory, Kafka-like broker: a topic with partitions, messages routed by key, each
 * partition an ordered log read by offset. It keeps every message it accepted (also
 * duplicates), which is what lets the tests count duplicates published.
 *
 * <p>Fault injection: {@link #setDown} (every publish fails, retryable),
 * {@link #loseAckEvery} (the message is stored but the acknowledgement is lost, so the
 * relay sees a timeout and publishes again) and {@link #setMaxPayloadBytes} (larger
 * messages are refused for good, the poison case).
 *
 * @author Animesh Kumar Dubey
 */
public final class MessageBroker {

    private final TimeSource clock;
    private final List<List<Message>> partitions = new ArrayList<>();
    private final Set<String> seen = new HashSet<>();
    private boolean down;
    private long ackLossEvery;
    private int maxPayloadBytes = 1_000_000;
    private long publishCalls;
    private long accepted;
    private long refusedUnavailable;
    private long refusedTooLarge;
    private long acksLost;

    /**
     * Creates the broker.
     *
     * @param clock      stamps {@code publishedAtMs}
     * @param partitions topic partitions
     */
    public MessageBroker(TimeSource clock, int partitions) {
        this.clock = clock;
        for (int i = 0; i < partitions; i++) {
            this.partitions.add(new ArrayList<>());
        }
    }

    /**
     * Publishes one message (synchronously, like a producer waiting for acks=all).
     *
     * @param m the message
     * @return the stored message with partition, offset and publish time
     * @throws PublishException if the broker is down, the message is too large, or the
     *                          acknowledgement was lost (the message is then stored anyway)
     */
    public synchronized Message publish(Message m) throws PublishException {
        publishCalls++;
        if (down) {
            refusedUnavailable++;
            throw new PublishException("BROKER_UNAVAILABLE", true);
        }
        if (m.payload().getBytes(StandardCharsets.UTF_8).length > maxPayloadBytes) {
            refusedTooLarge++;
            throw new PublishException("MESSAGE_TOO_LARGE", false);
        }
        int p = partitionOf(m.aggregateId());
        List<Message> log = partitions.get(p);
        Message stored = m.placed(p, log.size(), clock.millis());
        log.add(stored);
        accepted++;
        seen.add(m.eventId());
        if (ackLossEvery > 0 && accepted % ackLossEvery == 0) {
            acksLost++;
            throw new PublishException("REQUEST_TIMED_OUT", true);
        }
        return stored;
    }

    /**
     * @param aggregateId the key
     * @return its broker partition
     */
    public int partitionOf(String aggregateId) {
        return Hashing.bucket(aggregateId, partitions.size());
    }

    /** @return number of partitions */
    public int partitions() {
        return partitions.size();
    }

    /**
     * Reads messages in order.
     *
     * @param partition partition
     * @param offset    first offset
     * @param max       at most this many
     * @return the messages
     */
    public synchronized List<Message> fetch(int partition, long offset, int max) {
        List<Message> log = partitions.get(partition);
        int from = (int) Math.min(offset, log.size());
        int to = (int) Math.min(log.size(), (long) from + max);
        return List.copyOf(log.subList(from, to));
    }

    /**
     * @param partition partition
     * @return the next offset to be written
     */
    public synchronized long endOffset(int partition) {
        return partitions.get(partition).size();
    }

    /** @param down true makes every publish fail with {@code BROKER_UNAVAILABLE} */
    public synchronized void setDown(boolean down) {
        this.down = down;
    }

    /** @return true while down */
    public synchronized boolean isDown() {
        return down;
    }

    /** @param every lose the acknowledgement of every n-th accepted message (0 = never) */
    public synchronized void loseAckEvery(long every) {
        this.ackLossEvery = every;
    }

    /** @param bytes refuse larger payloads for good */
    public synchronized void setMaxPayloadBytes(int bytes) {
        this.maxPayloadBytes = bytes;
    }

    /** @return messages stored, duplicates included */
    public synchronized long accepted() {
        return accepted;
    }

    /** @return distinct event ids stored */
    public synchronized long distinctEvents() {
        return seen.size();
    }

    /** @return messages stored more than once (accepted minus distinct) */
    public synchronized long duplicates() {
        return accepted - seen.size();
    }

    /** @return publish calls, including refused ones */
    public synchronized long publishCalls() {
        return publishCalls;
    }

    /** @return publishes refused because the broker was down */
    public synchronized long refusedUnavailable() {
        return refusedUnavailable;
    }

    /** @return publishes refused as too large */
    public synchronized long refusedTooLarge() {
        return refusedTooLarge;
    }

    /** @return acknowledgements lost after the message was stored */
    public synchronized long acksLost() {
        return acksLost;
    }
}
