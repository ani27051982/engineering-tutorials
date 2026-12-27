package com.tutorials.messagequeue.replication;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;

/**
 * A producer for one partition with retries and up to {@code maxInFlight} unanswered
 * requests, driven step by step so tests can lose requests and responses on purpose.
 *
 * <p>Two classic problems of a retrying producer, and Kafka's fix:
 * <ul>
 *   <li><b>Duplicates.</b> The broker appended the record but the response was lost; the
 *       producer cannot tell and sends it again. A plain producer writes it twice. An
 *       idempotent producer (a producer id and a per-partition sequence number on every
 *       batch) is recognised by the broker, which answers with the original offset.</li>
 *   <li><b>Reordering.</b> With two requests in flight, if the first fails and the second
 *       succeeds, the retry of the first lands after the second. Without idempotence the
 *       only cure is {@code max.in.flight.requests.per.connection=1}: one batch per round
 *       trip, however long the round trip is. With idempotence the broker refuses the second
 *       (its sequence skips one: {@code OUT_OF_ORDER_SEQUENCE}), the producer retries both
 *       in sequence order and up to 5 requests may stay in flight.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class ProducerClient {

    /** What the network does to one request. */
    public enum Fault {
        /** Delivered and answered. */
        NONE,
        /** Never reached the broker; the producer times out and retries. */
        REQUEST_LOST,
        /** Appended by the broker, but the answer was lost; the producer times out and retries. */
        RESPONSE_LOST
    }

    /** One record in flight or waiting, with the sequence number it keeps across retries. */
    public static final class Batch {
        private final String value;
        private final int sequence;
        private int attempts;

        private Batch(String value, int sequence) {
            this.value = value;
            this.sequence = sequence;
        }

        /** @return the payload */
        public String value() {
            return value;
        }

        /** @return its sequence number (-1 without idempotence) */
        public int sequence() {
            return sequence;
        }

        /** @return how many times it was sent */
        public int attempts() {
            return attempts;
        }

        @Override
        public String toString() {
            return value + "#" + sequence;
        }
    }

    private final ReplicatedPartition partition;
    private final Acks acks;
    private final long producerId;
    private final short producerEpoch;
    private final int maxInFlight;
    private final Deque<Batch> ready = new ArrayDeque<>();
    private final List<Batch> inFlight = new ArrayList<>();
    private final List<String> acked = new ArrayList<>();
    private int nextSequence;
    private long clockMs;

    /**
     * Creates a producer.
     *
     * @param cluster     the cluster (gives the producer id)
     * @param topic       topic name
     * @param partition   partition number
     * @param acks        acks setting
     * @param idempotent  attach a producer id and sequence numbers
     * @param maxInFlight {@code max.in.flight.requests.per.connection}, 1 to 5
     */
    public ProducerClient(ReplicationCluster cluster, String topic, int partition, Acks acks, boolean idempotent,
                          int maxInFlight) {
        if (maxInFlight < 1 || maxInFlight > 5) {
            throw new IllegalArgumentException("maxInFlight must be between 1 and 5");
        }
        this.partition = cluster.partition(topic, partition);
        this.acks = acks;
        this.producerId = idempotent ? cluster.initProducerId() : -1;
        this.producerEpoch = 0;
        this.maxInFlight = maxInFlight;
    }

    /**
     * Queues a record.
     *
     * @param value payload
     * @return its batch
     */
    public Batch send(String value) {
        Batch b = new Batch(value, producerId >= 0 ? nextSequence++ : -1);
        ready.addLast(b);
        return b;
    }

    /**
     * Sends queued batches while fewer than {@code maxInFlight} are unanswered.
     *
     * @return the batches just put on the wire, in send order
     */
    public List<Batch> dispatch() {
        List<Batch> sent = new ArrayList<>();
        while (inFlight.size() < maxInFlight && !ready.isEmpty()) {
            Batch b = ready.pollFirst();
            b.attempts++;
            inFlight.add(b);
            sent.add(b);
        }
        return sent;
    }

    /**
     * Lets the network deliver (or lose) one in-flight request.
     *
     * @param b     a batch returned by {@link #dispatch()}
     * @param fault what happens on the wire
     * @return the broker's answer as the producer sees it (a timeout when anything was lost)
     */
    public ProduceResult deliver(Batch b, Fault fault) {
        if (!inFlight.remove(b)) {
            throw new IllegalStateException(b + " is not in flight");
        }
        ProduceResult r = null;
        if (fault != Fault.REQUEST_LOST) {
            r = partition.append(ReplicatedPartition.ANY_BROKER, acks, producerId, producerEpoch, b.sequence,
                    List.of(new KeyValue(null, b.value)), clockMs++);
        }
        if (fault != Fault.NONE) {
            requeue(b);
            return ProduceResult.failed(partition.id(), ProduceError.REQUEST_TIMED_OUT, -1);
        }
        if (r.ok()) {
            acked.add(b.value);
        } else if (r.error().retriable()) {
            requeue(b);
        }
        return r;
    }

    private void requeue(Batch b) {
        if (producerId >= 0) {
            // Idempotent: retries go out strictly in sequence order.
            List<Batch> all = new ArrayList<>(ready);
            all.add(b);
            all.sort(Comparator.comparingInt(Batch::sequence));
            ready.clear();
            ready.addAll(all);
        } else {
            ready.addFirst(b);
        }
    }

    /** @return payloads acknowledged so far, in acknowledgement order */
    public List<String> acked() {
        return List.copyOf(acked);
    }

    /** @return batches waiting to be sent */
    public int queued() {
        return ready.size();
    }

    /** @return the producer id, or -1 */
    public long producerId() {
        return producerId;
    }
}
