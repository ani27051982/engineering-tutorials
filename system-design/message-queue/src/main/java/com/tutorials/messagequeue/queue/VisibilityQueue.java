package com.tutorials.messagequeue.queue;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * An SQS-style queue (example 5): no offsets and no partitions; each message is
 * leased to one consumer at a time and deleted when done.
 *
 * <ul>
 *   <li>{@link #receive} hides a message for the visibility timeout and returns a fresh
 *       receipt handle. If the consumer crashes, the message simply becomes visible again
 *       when the timeout passes: at-least-once delivery without any consumer state.</li>
 *   <li>{@link #delete} needs the <em>latest</em> receipt handle. A slow consumer whose
 *       lease expired holds a stale handle and cannot delete the copy that someone else is
 *       now processing (SQS returns success but may not delete; here it returns false).</li>
 *   <li>Every receive counts. A message received {@code maxReceiveCount} times without
 *       being deleted is a "poison message"; the next receive moves it to the dead letter
 *       queue (DLQ) instead of handing it out again, so it cannot block the queue forever.</li>
 * </ul>
 *
 * <p>Messages are returned oldest first, which makes the examples predictable; a
 * standard SQS queue only tries to keep order. Ids are {@code <queue>-1, <queue>-2, ...}
 * so tests need no random UUIDs. All public methods are synchronized.
 *
 * @author Animesh Kumar Dubey
 */
public final class VisibilityQueue {

    /** Longest visibility timeout, the same as in SQS. */
    public static final Duration MAX_VISIBILITY_TIMEOUT = Duration.ofHours(12);

    private final String name;
    private final Clock clock;
    private final Duration visibilityTimeout;
    private final int maxReceiveCount;
    private final VisibilityQueue deadLetterQueue;
    private final Map<String, Message> messages = new LinkedHashMap<>();
    private long nextId = 1;
    private int movedToDeadLetter;

    /** Mutable bookkeeping for one stored message. */
    private static final class Message {
        final String id;
        final String body;
        final long sentAt;
        int receiveCount;
        long invisibleUntil;
        String receiptHandle;

        Message(String id, String body, long sentAt) {
            this.id = id;
            this.body = body;
            this.sentAt = sentAt;
        }
    }

    /**
     * Creates a queue.
     *
     * @param name              queue name
     * @param clock             injected clock
     * @param visibilityTimeout how long a received message stays hidden by default, 0 to 12 hours
     * @param maxReceiveCount   receives allowed before a message goes to the DLQ (ignored without a DLQ)
     * @param deadLetterQueue   where poison messages go, or {@code null} for none
     */
    public VisibilityQueue(String name, Clock clock, Duration visibilityTimeout, int maxReceiveCount,
                           VisibilityQueue deadLetterQueue) {
        if (name == null || !name.matches("[A-Za-z0-9_-]{1,80}")) {
            throw new IllegalArgumentException("queue name must be 1-80 of [A-Za-z0-9_-]");
        }
        requireValid(visibilityTimeout);
        if (deadLetterQueue != null && maxReceiveCount < 1) {
            throw new IllegalArgumentException("maxReceiveCount must be >= 1 with a dead letter queue");
        }
        if (deadLetterQueue == this) {
            throw new IllegalArgumentException("a queue cannot be its own dead letter queue");
        }
        this.name = name;
        this.clock = clock;
        this.visibilityTimeout = visibilityTimeout;
        this.maxReceiveCount = maxReceiveCount;
        this.deadLetterQueue = deadLetterQueue;
    }

    /**
     * Sends a message.
     *
     * @param body payload
     * @return the new message id
     */
    public synchronized String send(String body) {
        if (body == null) {
            throw new IllegalArgumentException("body is required");
        }
        String id = name + "-" + nextId++;
        messages.put(id, new Message(id, body, clock.millis()));
        return id;
    }

    /**
     * Receives up to {@code max} visible messages with the queue's visibility timeout.
     *
     * @param max 1 to 10, as in SQS
     * @return the leased messages, oldest first
     */
    public List<ReceivedMessage> receive(int max) {
        return receive(max, visibilityTimeout);
    }

    /**
     * Receives up to {@code max} visible messages, hiding them for {@code timeout}.
     *
     * @param max     1 to 10, as in SQS
     * @param timeout how long they stay invisible, 0 to 12 hours
     * @return the leased messages, oldest first
     */
    public synchronized List<ReceivedMessage> receive(int max, Duration timeout) {
        if (max < 1 || max > 10) {
            throw new IllegalArgumentException("max must be between 1 and 10");
        }
        requireValid(timeout);
        long now = clock.millis();
        List<ReceivedMessage> out = new ArrayList<>();
        Iterator<Message> it = messages.values().iterator();
        while (it.hasNext() && out.size() < max) {
            Message m = it.next();
            if (m.invisibleUntil > now) {
                continue; // leased to someone else
            }
            if (deadLetterQueue != null && m.receiveCount >= maxReceiveCount) {
                // Check at receive time, as SQS does: the message has had its chances.
                it.remove();
                deadLetterQueue.moveIn(m.id, m.body, m.sentAt);
                movedToDeadLetter++;
                continue;
            }
            m.receiveCount++;
            m.invisibleUntil = now + timeout.toMillis();
            m.receiptHandle = m.id + "#" + m.receiveCount;
            out.add(new ReceivedMessage(m.id, m.receiptHandle, m.body, m.receiveCount, m.sentAt));
        }
        return out;
    }

    /**
     * Deletes a message: the consumer is done with it.
     *
     * @param receiptHandle the handle from the latest receive
     * @return true if deleted; false if the handle is stale (the message was received
     *         again since) or the message is already gone
     */
    public synchronized boolean delete(String receiptHandle) {
        Optional<Message> m = byReceipt(receiptHandle);
        m.ifPresent(found -> messages.remove(found.id));
        return m.isPresent();
    }

    /**
     * Extends (or shortens) a lease, for example a consumer that needs more time. Zero
     * makes the message visible again at once (give it back).
     *
     * @param receiptHandle the handle from the latest receive
     * @param timeout       new invisibility period, counted from now, 0 to 12 hours
     * @return true if changed; false for a stale or unknown handle
     */
    public synchronized boolean changeVisibility(String receiptHandle, Duration timeout) {
        requireValid(timeout);
        Optional<Message> m = byReceipt(receiptHandle);
        m.ifPresent(found -> found.invisibleUntil = clock.millis() + timeout.toMillis());
        return m.isPresent();
    }

    /** @return visible, in-flight and moved-to-DLQ counts */
    public synchronized QueueStats stats() {
        long now = clock.millis();
        int inFlight = (int) messages.values().stream().filter(m -> m.invisibleUntil > now).count();
        return new QueueStats(messages.size() - inFlight, inFlight, movedToDeadLetter);
    }

    /** @return queue name */
    public String name() {
        return name;
    }

    /** @return the dead letter queue, if configured */
    public Optional<VisibilityQueue> deadLetterQueue() {
        return Optional.ofNullable(deadLetterQueue);
    }

    /** @return receives allowed before the DLQ */
    public int maxReceiveCount() {
        return maxReceiveCount;
    }

    /** @return the default visibility timeout */
    public Duration visibilityTimeout() {
        return visibilityTimeout;
    }

    private static void requireValid(Duration timeout) {
        // Without an upper limit, now + timeout can overflow to a time in the past.
        if (timeout.isNegative() || timeout.compareTo(MAX_VISIBILITY_TIMEOUT) > 0) {
            throw new IllegalArgumentException("visibility timeout must be between 0 and 12 hours");
        }
    }

    private synchronized void moveIn(String id, String body, long sentAt) {
        // Keep the original id and send time so the failure can be traced; the receive
        // count starts again because the DLQ has its own consumers (often a human).
        messages.put(id, new Message(id, body, sentAt));
    }

    private Optional<Message> byReceipt(String receiptHandle) {
        if (receiptHandle == null) {
            return Optional.empty();
        }
        int hash = receiptHandle.lastIndexOf('#');
        Message m = hash < 0 ? null : messages.get(receiptHandle.substring(0, hash));
        // Only the newest handle counts; an older one belongs to an expired lease.
        return m != null && receiptHandle.equals(m.receiptHandle) ? Optional.of(m) : Optional.empty();
    }
}
