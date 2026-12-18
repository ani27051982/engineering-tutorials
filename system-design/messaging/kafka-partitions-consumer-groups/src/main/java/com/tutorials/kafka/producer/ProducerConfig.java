package com.tutorials.kafka.producer;

import com.tutorials.kafka.broker.Acks;

/**
 * Producer settings, named after the Kafka client configs they model.
 *
 * @param acks                  {@code acks}
 * @param lingerMicros          {@code linger.ms}: how long a batch waits for more records
 * @param batchSizeBytes        {@code batch.size}: a batch this big is sent at once
 * @param maxInFlight           {@code max.in.flight.requests.per.connection}
 * @param retries               {@code retries}
 * @param retryBackoffMicros    {@code retry.backoff.ms}
 * @param requestTimeoutMicros  {@code request.timeout.ms}
 * @param deliveryTimeoutMicros {@code delivery.timeout.ms}: give up on a record this old
 * @param idempotent            {@code enable.idempotence}: sequence numbers per partition
 * @param compression           compress each batch ({@code compression.type}, modelled by {@link com.tutorials.kafka.core.Lz})
 * @param nullKeys              how records without a key are spread
 * @author Animesh Kumar Dubey
 */
public record ProducerConfig(Acks acks, long lingerMicros, int batchSizeBytes, int maxInFlight, int retries,
                             long retryBackoffMicros, long requestTimeoutMicros, long deliveryTimeoutMicros,
                             boolean idempotent, boolean compression, Partitioner.NullKeys nullKeys) {

    /** @return acks=all, linger 5 ms, 16 KB batches, 5 in flight, idempotent, compressed, sticky */
    public static ProducerConfig defaults() {
        return new ProducerConfig(Acks.ALL, 5_000, 16_384, 5, Integer.MAX_VALUE, 100_000, 1_000_000, 10_000_000,
                true, true, Partitioner.NullKeys.STICKY);
    }

    /**
     * @param a acks
     * @return a copy
     */
    public ProducerConfig withAcks(Acks a) {
        return new ProducerConfig(a, lingerMicros, batchSizeBytes, maxInFlight, retries, retryBackoffMicros,
                requestTimeoutMicros, deliveryTimeoutMicros, idempotent, compression, nullKeys);
    }

    /**
     * @param micros linger
     * @return a copy
     */
    public ProducerConfig withLinger(long micros) {
        return new ProducerConfig(acks, micros, batchSizeBytes, maxInFlight, retries, retryBackoffMicros,
                requestTimeoutMicros, deliveryTimeoutMicros, idempotent, compression, nullKeys);
    }

    /**
     * @param bytes batch size
     * @return a copy
     */
    public ProducerConfig withBatchSize(int bytes) {
        return new ProducerConfig(acks, lingerMicros, bytes, maxInFlight, retries, retryBackoffMicros,
                requestTimeoutMicros, deliveryTimeoutMicros, idempotent, compression, nullKeys);
    }

    /**
     * @param on idempotence
     * @return a copy
     */
    public ProducerConfig withIdempotence(boolean on) {
        return new ProducerConfig(acks, lingerMicros, batchSizeBytes, maxInFlight, retries, retryBackoffMicros,
                requestTimeoutMicros, deliveryTimeoutMicros, on, compression, nullKeys);
    }

    /**
     * @param on compression
     * @return a copy
     */
    public ProducerConfig withCompression(boolean on) {
        return new ProducerConfig(acks, lingerMicros, batchSizeBytes, maxInFlight, retries, retryBackoffMicros,
                requestTimeoutMicros, deliveryTimeoutMicros, idempotent, on, nullKeys);
    }

    /**
     * @param n max in flight
     * @return a copy
     */
    public ProducerConfig withMaxInFlight(int n) {
        return new ProducerConfig(acks, lingerMicros, batchSizeBytes, n, retries, retryBackoffMicros,
                requestTimeoutMicros, deliveryTimeoutMicros, idempotent, compression, nullKeys);
    }

    /**
     * @param n retries
     * @param backoffMicros retry back-off
     * @return a copy
     */
    public ProducerConfig withRetries(int n, long backoffMicros) {
        return new ProducerConfig(acks, lingerMicros, batchSizeBytes, maxInFlight, n, backoffMicros,
                requestTimeoutMicros, deliveryTimeoutMicros, idempotent, compression, nullKeys);
    }

    /**
     * @param micros request timeout
     * @return a copy
     */
    public ProducerConfig withRequestTimeout(long micros) {
        return new ProducerConfig(acks, lingerMicros, batchSizeBytes, maxInFlight, retries, retryBackoffMicros,
                micros, deliveryTimeoutMicros, idempotent, compression, nullKeys);
    }

    /**
     * @param n null-key strategy
     * @return a copy
     */
    public ProducerConfig withNullKeys(Partitioner.NullKeys n) {
        return new ProducerConfig(acks, lingerMicros, batchSizeBytes, maxInFlight, retries, retryBackoffMicros,
                requestTimeoutMicros, deliveryTimeoutMicros, idempotent, compression, n);
    }
}
