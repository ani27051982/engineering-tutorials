package com.tutorials.kafka.producer;

import com.tutorials.kafka.broker.Acks;
import com.tutorials.kafka.broker.Errors;
import com.tutorials.kafka.broker.ProduceResult;
import com.tutorials.kafka.core.Message;
import com.tutorials.kafka.core.TopicPartition;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.LongSupplier;

/**
 * The producer client: partitioner, record accumulator and sender, with no network of its
 * own. The caller moves requests: {@link #drain} hands out the requests that are ready,
 * and the caller reports back with {@link #onResponse} or {@link #onTimeout}. The
 * simulation delivers them over a modelled network. The HTTP service does not use this
 * class: its clients post records straight to the brokers.
 *
 * <ul>
 *   <li><b>Batching:</b> records for a partition collect in a batch until it holds
 *       {@code batch.size} bytes or is {@code linger.ms} old. One request carries at most one
 *       batch per partition, for every partition the same broker leads.</li>
 *   <li><b>In flight:</b> at most {@code max.in.flight} unanswered requests per broker.</li>
 *   <li><b>Retries:</b> a batch that failed with a retriable error goes back to the front of
 *       its partition's queue after {@code retry.backoff.ms}. Without idempotence the batches
 *       sent after it may already have been written, so the retry lands behind them: the
 *       partition's order is no longer the send order. And a batch whose response was lost
 *       is written twice.</li>
 *   <li><b>Idempotence:</b> the producer has an id and numbers every record per partition. The
 *       leader refuses a gap (OUT_OF_ORDER_SEQUENCE, retried after the earlier batch) and
 *       answers a repeat with the old offset (DUPLICATE_SEQUENCE), so retries keep order and
 *       never duplicate.</li>
 *   <li><b>Giving up:</b> a batch older than {@code delivery.timeout.ms} fails, sent or not. Its
 *       sequence numbers are used up, so the leader sees a gap in front of every later batch.
 *       The producer then starts that partition again with a fresh id and sequence number 0
 *       (Kafka raises the producer's epoch for the same purpose).</li>
 * </ul>
 * The queues have no size limit of their own ({@code buffer.memory} is not modelled); only the
 * delivery timeout keeps them from growing for ever.
 *
 * @author Animesh Kumar Dubey
 */
public final class Producer {

    /** What the producer needs to know about the cluster (its metadata cache). */
    public interface Metadata {
        /**
         * @param topic topic
         * @return partition count
         */
        int partitions(String topic);

        /**
         * @param tp partition
         * @return leader broker id, or -1
         */
        int leader(TopicPartition tp);
    }

    /** Receives the outcome of every batch: written (with offsets) or failed for good. */
    public interface Listener {
        /**
         * @param batch  the batch
         * @param result written ({@link ProduceResult#written()}) or the final error
         * @param now    current time
         */
        void onComplete(Batch batch, ProduceResult result, long now);
    }

    private final ProducerConfig cfg;
    private final Metadata metadata;
    private final Partitioner partitioner;
    private final LongSupplier newProducerIds;
    private final long producerId;
    private final Listener listener;
    private final Map<TopicPartition, LinkedList<Batch>> queues = new TreeMap<>();
    private final Map<TopicPartition, Integer> nextSeq = new HashMap<>();
    /** Partitions that were started again with an id other than {@link #producerId}. */
    private final Map<TopicPartition, Long> partitionId = new HashMap<>();
    private final Set<TopicPartition> startAgain = new HashSet<>();
    /** Batches sent and not yet answered or timed out, per partition. */
    private final Map<TopicPartition, Integer> batchesInFlight = new HashMap<>();
    private final Map<Integer, Integer> inFlight = new HashMap<>();
    /** Per partition: send index of every batch sent and not yet resolved (idempotent only). */
    private final Map<TopicPartition, java.util.TreeSet<Long>> unresolved = new HashMap<>();
    private final Map<TopicPartition, Long> sendIndex = new HashMap<>();
    private final Map<Long, ProduceRequest> outstanding = new LinkedHashMap<>();
    private long nextBatchId;
    private long nextRequestId;

    private long recordsSent;
    private long requestsSent;
    private long batchesSent;
    private long bytesSent;
    private long uncompressedBytes;
    private long retries;
    private long failedRecords;
    private long duplicateAnswers;
    private long outOfOrderAnswers;

    /**
     * @param cfg            settings
     * @param metadata       partition counts and leaders
     * @param newProducerIds gives a new, unused id from the cluster on every call (not called
     *                       when the producer is not idempotent)
     * @param seed           random seed for the sticky partitioner
     * @param listener       batch outcomes
     */
    public Producer(ProducerConfig cfg, Metadata metadata, LongSupplier newProducerIds, long seed,
                    Listener listener) {
        if (cfg.idempotent() && cfg.acks() != Acks.ALL) {
            throw new IllegalArgumentException("an idempotent producer needs acks=all");
        }
        this.cfg = cfg;
        this.metadata = metadata;
        this.partitioner = new Partitioner(cfg.nullKeys(), seed);
        this.newProducerIds = newProducerIds;
        this.producerId = cfg.idempotent() ? newProducerIds.getAsLong() : -1;
        this.listener = listener;
    }

    /** @return settings */
    public ProducerConfig config() {
        return cfg;
    }

    /**
     * @return the id the producer started with, or -1 when not idempotent; a partition that was
     *         started again has another one, so a request uses {@link Batch#producerId()}
     */
    public long producerId() {
        return producerId;
    }

    /**
     * Adds a record to its partition's open batch.
     *
     * @param topic topic
     * @param key   key or null
     * @param value value
     * @param tag   anything the caller wants back with the outcome
     * @param now   current time (the record's timestamp)
     * @return the partition chosen
     */
    public TopicPartition send(String topic, String key, String value, Object tag, long now) {
        int partitions = metadata.partitions(topic);
        Message m = new Message(key, value, now);
        int p = partitioner.partition(topic, key, partitions);
        TopicPartition tp = new TopicPartition(topic, p);
        LinkedList<Batch> q = queues.computeIfAbsent(tp, k -> new LinkedList<>());
        Batch last = q.peekLast();
        if (last != null && !last.closed && last.size() > 0 && last.bytes + m.sizeBytes() > cfg.batchSizeBytes()) {
            close(last, key == null, partitions);
            if (key == null) {
                p = partitioner.partition(topic, null, partitions);
                tp = new TopicPartition(topic, p);
                q = queues.computeIfAbsent(tp, k -> new LinkedList<>());
                last = q.peekLast();
            }
        }
        if (last == null || last.closed) {
            last = new Batch(nextBatchId++, tp, now);
            q.addLast(last);
        }
        last.add(m, tag);
        if (last.bytes >= cfg.batchSizeBytes()) {
            close(last, key == null, partitions);
        }
        return tp;
    }

    private void close(Batch b, boolean nullKey, int partitions) {
        if (!b.closed) {
            b.closed = true;
            if (nullKey) {
                partitioner.onBatchClosed(b.tp.topic(), b.tp.partition(), partitions);
            }
        }
    }

    private boolean ready(Batch b, LinkedList<Batch> q, long now) {
        if (now < b.retryAtMicros) {
            return false;
        }
        return b.closed || q.size() > 1 || now - b.createdMicros >= cfg.lingerMicros();
    }

    /**
     * Takes every ready batch whose leader has room for another request in flight.
     *
     * @param now current time
     * @return requests to deliver, at most one per broker
     */
    public List<ProduceRequest> drain(long now) {
        giveUpOldBatches(now);
        Map<Integer, List<Batch>> byBroker = new TreeMap<>();
        for (Map.Entry<TopicPartition, LinkedList<Batch>> e : queues.entrySet()) {
            LinkedList<Batch> q = e.getValue();
            if (q.isEmpty() || startAgain.contains(e.getKey())) {
                continue;
            }
            Batch head = q.peekFirst();
            int leader = metadata.leader(e.getKey());
            if (leader < 0 || !ready(head, q, now)
                    || inFlight.getOrDefault(leader, 0) >= cfg.maxInFlight() && cfg.acks() != Acks.ZERO) {
                continue;
            }
            // Idempotent: a new batch may be at most max.in.flight batches ahead of the oldest
            // batch whose outcome is still unknown (in flight, or waiting to be retried), even
            // across a leader change. So when that batch is retried it is still among the last
            // five the leader remembers and is recognised as a duplicate, instead of being
            // refused as out of order forever.
            if (producerId >= 0 && head.attempts == 0) {
                java.util.TreeSet<Long> open = unresolved.get(e.getKey());
                long idx = sendIndex.getOrDefault(e.getKey(), 0L);
                if (open != null && !open.isEmpty() && idx - open.first() >= cfg.maxInFlight()) {
                    continue;
                }
            }
            q.pollFirst();
            if (!head.closed) {
                close(head, head.messages.get(0).key() == null, metadata.partitions(e.getKey().topic()));
            }
            if (producerId >= 0 && head.attempts == 0) {
                long idx = sendIndex.getOrDefault(head.tp, 0L);
                head.sendIndex = idx;
                sendIndex.put(head.tp, idx + 1);
                unresolved.computeIfAbsent(head.tp, k -> new java.util.TreeSet<>()).add(idx);
            }
            if (producerId >= 0 && head.firstSeq < 0) {
                int seq = nextSeq.getOrDefault(head.tp, 0);
                head.firstSeq = seq;
                head.producerId = partitionId.getOrDefault(head.tp, producerId);
                nextSeq.put(head.tp, seq + head.size());
            }
            if (producerId >= 0) {
                head.sentAsOldest = unresolved.get(head.tp).first() == head.sendIndex;
                batchesInFlight.merge(head.tp, 1, Integer::sum);
            }
            byBroker.computeIfAbsent(leader, k -> new ArrayList<>()).add(head);
        }
        List<ProduceRequest> out = new ArrayList<>();
        for (Map.Entry<Integer, List<Batch>> e : byBroker.entrySet()) {
            int bytes = 0;
            for (Batch b : e.getValue()) {
                b.attempts++;
                bytes += b.wireBytes(cfg.compression());
                uncompressedBytes += b.bytes;
                recordsSent += b.size();
                batchesSent++;
            }
            bytesSent += bytes;
            requestsSent++;
            boolean response = cfg.acks() != Acks.ZERO;
            ProduceRequest r = new ProduceRequest(nextRequestId++, e.getKey(), List.copyOf(e.getValue()), now, bytes,
                    response);
            out.add(r);
            if (response) {
                inFlight.merge(e.getKey(), 1, Integer::sum);
                outstanding.put(r.id(), r);
            } else {
                for (Batch b : r.batches()) {
                    listener.onComplete(b, new ProduceResult(Errors.NONE, -1, -1, -1), now);
                }
            }
        }
        return out;
    }

    /** Fails every waiting batch older than the delivery timeout, also one that was never sent. */
    private void giveUpOldBatches(long now) {
        List<Batch> expired = new ArrayList<>();
        for (LinkedList<Batch> q : queues.values()) {
            while (!q.isEmpty() && now - q.peekFirst().createdMicros >= cfg.deliveryTimeoutMicros()) {
                expired.add(q.pollFirst());
            }
        }
        for (Batch b : expired) {
            close(b, b.messages.get(0).key() == null, metadata.partitions(b.tp.topic()));
            Errors why = b.lastError != null ? b.lastError
                    : metadata.leader(b.tp) < 0 ? Errors.LEADER_NOT_AVAILABLE : Errors.REQUEST_TIMED_OUT;
            fail(b, ProduceResult.failed(why), now);
        }
    }

    private void fail(Batch b, ProduceResult res, long now) {
        if (b.attempts > 0) {
            resolved(b);
        }
        failedRecords += b.size();
        listener.onComplete(b, res, now);
    }

    /**
     * Gives a partition a fresh producer id and sequence number 0 once none of its batches is in
     * flight any more. The batches still queued behind the gap were refused, so they are not in
     * the log, and they are numbered again in the order they were first sent.
     */
    private void startAgainIfQuiet(TopicPartition tp) {
        if (batchesInFlight.getOrDefault(tp, 0) > 0 || !startAgain.remove(tp)) {
            return;
        }
        partitionId.put(tp, newProducerIds.getAsLong());
        nextSeq.put(tp, 0);
        for (Batch b : queues.getOrDefault(tp, new LinkedList<>())) {
            b.firstSeq = -1;
        }
    }

    /**
     * @param now current time
     * @return when {@link #drain} next has something to send (ignoring in-flight limits),
     *         or {@link Long#MAX_VALUE} if every queue is empty
     */
    public long nextReadyMicros(long now) {
        long t = Long.MAX_VALUE;
        for (LinkedList<Batch> q : queues.values()) {
            Batch b = q.peekFirst();
            if (b == null) {
                continue;
            }
            long at = (b.closed || q.size() > 1) ? now : b.createdMicros + cfg.lingerMicros();
            t = Math.min(t, Math.max(at, b.retryAtMicros));
        }
        return t;
    }

    /**
     * The broker answered a request.
     *
     * @param requestId request id
     * @param results   batch id to the leader's answer for it
     * @param now       current time
     */
    public void onResponse(long requestId, Map<Long, ProduceResult> results, long now) {
        ProduceRequest r = outstanding.remove(requestId);
        if (r == null) {
            return; // already timed out and retried: a late answer is ignored
        }
        inFlight.merge(r.broker(), -1, Integer::sum);
        for (Batch b : r.batches()) {
            ProduceResult res = results.get(b.id);
            handle(b, res == null ? ProduceResult.failed(Errors.REQUEST_TIMED_OUT) : res, now);
        }
    }

    /**
     * No answer within the request timeout: every batch in it is retried (it may or may not
     * have been written).
     *
     * @param requestId request id
     * @param now       current time
     */
    public void onTimeout(long requestId, long now) {
        ProduceRequest r = outstanding.remove(requestId);
        if (r == null) {
            return;
        }
        inFlight.merge(r.broker(), -1, Integer::sum);
        for (Batch b : r.batches()) {
            handle(b, ProduceResult.failed(Errors.REQUEST_TIMED_OUT), now);
        }
    }

    private void resolved(Batch b) {
        if (producerId >= 0) {
            unresolved.get(b.tp).remove(b.sendIndex);
        }
    }

    private void handle(Batch b, ProduceResult res, long now) {
        if (producerId >= 0) {
            batchesInFlight.merge(b.tp, -1, Integer::sum);
        }
        // Refused for a gap although no earlier batch was open when it was sent: what is missing
        // will never come, because the producer gave it up (or the brokers lost it).
        if (res.error() == Errors.OUT_OF_ORDER_SEQUENCE && b.sentAsOldest) {
            startAgain.add(b.tp);
        }
        complete(b, res, now);
        startAgainIfQuiet(b.tp);
    }

    private void complete(Batch b, ProduceResult res, long now) {
        if (res.error() == Errors.DUPLICATE_SEQUENCE) {
            duplicateAnswers++;
        }
        if (res.error() == Errors.OUT_OF_ORDER_SEQUENCE) {
            outOfOrderAnswers++;
        }
        if (res.written()) {
            resolved(b);
            listener.onComplete(b, res, now);
            return;
        }
        boolean retry = res.error().retriable() && b.attempts <= cfg.retries()
                && now - b.createdMicros < cfg.deliveryTimeoutMicros();
        if (!retry) {
            fail(b, res, now);
            return;
        }
        b.lastError = res.error();
        retries++;
        b.retryAtMicros = now + cfg.retryBackoffMicros();
        b.closed = true;
        LinkedList<Batch> q = queues.computeIfAbsent(b.tp, k -> new LinkedList<>());
        int at = 0;
        if (b.sendIndex >= 0) {
            while (at < q.size() && q.get(at).sendIndex >= 0 && q.get(at).sendIndex < b.sendIndex) {
                at++;
            }
        }
        q.add(at, b);
    }

    /** @return requests sent and not yet answered or timed out */
    public List<ProduceRequest> outstanding() {
        return List.copyOf(outstanding.values());
    }

    /** @return records waiting in batches (not yet sent, or waiting to be retried) */
    public int queuedRecords() {
        int n = 0;
        for (LinkedList<Batch> q : queues.values()) {
            for (Batch b : q) {
                n += b.size();
            }
        }
        return n;
    }

    /** @return records sent, counting each attempt */
    public long recordsSent() {
        return recordsSent;
    }

    /** @return requests sent */
    public long requestsSent() {
        return requestsSent;
    }

    /** @return batches sent, counting each attempt */
    public long batchesSent() {
        return batchesSent;
    }

    /** @return bytes on the wire */
    public long bytesSent() {
        return bytesSent;
    }

    /** @return bytes before compression */
    public long uncompressedBytes() {
        return uncompressedBytes;
    }

    /** @return batch retries */
    public long retries() {
        return retries;
    }

    /** @return records given up on */
    public long failedRecords() {
        return failedRecords;
    }

    /** @return batches the leader recognised as already written */
    public long duplicateAnswers() {
        return duplicateAnswers;
    }

    /** @return batches the leader refused as out of order */
    public long outOfOrderAnswers() {
        return outOfOrderAnswers;
    }
}
