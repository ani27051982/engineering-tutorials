package com.tutorials.payments.checkout;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.function.Consumer;

/**
 * An in-memory, at-least-once message bus with fault injection: it can deliver every
 * n-th message twice and shuffle each batch (seeded), the two things real brokers do
 * under failover and consumer rebalancing.
 *
 * <p>A handler that throws gets the message again on a later pass, up to five times;
 * after that it is parked as a dead letter for a person to look at. A handler that dies (an
 * {@code Error}: the process is gone) has acknowledged nothing, so its message and the rest
 * of the batch stay in the queue.
 *
 * @author Animesh Kumar Dubey
 */
public final class MessageBus {

    private record Pending(Message message, int failures) {
    }

    private final Map<String, List<Consumer<Message>>> subscribers = new LinkedHashMap<>();
    private final Deque<Pending> queue = new ArrayDeque<>();
    private final List<Message> deadLetters = new ArrayList<>();
    private int duplicateEvery;
    private SplittableRandom reorder;
    private long published;
    private long delivered;

    /**
     * @param type    message type
     * @param handler called for every delivery of that type
     */
    public synchronized void subscribe(String type, Consumer<Message> handler) {
        subscribers.computeIfAbsent(type, t -> new ArrayList<>()).add(handler);
    }

    /**
     * Delivers every {@code n}-th published message twice (0 turns it off).
     *
     * @param n period
     * @return this
     */
    public synchronized MessageBus duplicateEvery(int n) {
        this.duplicateEvery = n;
        return this;
    }

    /**
     * Shuffles each batch before delivering it.
     *
     * @param seed random seed
     * @return this
     */
    public synchronized MessageBus reorder(long seed) {
        this.reorder = new SplittableRandom(seed);
        return this;
    }

    /** @param m the message to queue */
    public synchronized void publish(Message m) {
        published++;
        queue.add(new Pending(m, 0));
        if (duplicateEvery > 0 && published % duplicateEvery == 0) {
            queue.add(new Pending(m, 0));
        }
    }

    /**
     * Delivers until the queue is empty (handlers may publish more only through their
     * outbox, so this ends).
     *
     * @return deliveries made
     */
    public int deliverAll() {
        int n = 0;
        while (true) {
            List<Pending> batch;
            synchronized (this) {
                if (queue.isEmpty()) {
                    return n;
                }
                batch = new ArrayList<>(queue);
                queue.clear();
                if (reorder != null) {
                    for (int i = batch.size() - 1; i > 0; i--) {
                        int j = reorder.nextInt(i + 1);
                        Pending t = batch.get(i);
                        batch.set(i, batch.get(j));
                        batch.set(j, t);
                    }
                }
            }
            for (int i = 0; i < batch.size(); i++) {
                Pending p = batch.get(i);
                List<Consumer<Message>> handlers;
                synchronized (this) {
                    delivered++;
                    handlers = List.copyOf(subscribers.getOrDefault(p.message().type(), List.of()));
                }
                n++;
                try {
                    handlers.forEach(h -> h.accept(p.message()));
                } catch (RuntimeException e) {
                    synchronized (this) {
                        if (p.failures() + 1 >= 5) {
                            deadLetters.add(p.message());
                        } else {
                            queue.add(new Pending(p.message(), p.failures() + 1));
                        }
                    }
                } catch (Error died) {
                    synchronized (this) {
                        queue.addAll(batch.subList(i, batch.size()));
                    }
                    throw died;
                }
            }
        }
    }

    /** @return messages published (by the relay) */
    public synchronized long published() {
        return published;
    }

    /** @return deliveries made, duplicates included */
    public synchronized long delivered() {
        return delivered;
    }

    /** @return messages whose handler failed five times */
    public synchronized List<Message> deadLetters() {
        return List.copyOf(deadLetters);
    }
}
