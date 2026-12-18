package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.kafka.broker.Acks;
import com.tutorials.kafka.broker.Errors;
import com.tutorials.kafka.broker.ProduceResult;
import com.tutorials.kafka.core.Lz;
import com.tutorials.kafka.core.Murmur2;
import com.tutorials.kafka.core.TopicPartition;
import com.tutorials.kafka.core.Zipf;
import com.tutorials.kafka.producer.Batch;
import com.tutorials.kafka.producer.Partitioner;
import com.tutorials.kafka.producer.ProduceRequest;
import com.tutorials.kafka.producer.Producer;
import com.tutorials.kafka.producer.ProducerConfig;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The partitioner, compression, batching and the producer's retry bookkeeping.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ProducerTest {

    private static final long MS = 1_000;

    @Test
    void murmur2MatchesKafkasTestVectors() {
        Map<String, Integer> vectors = Map.of("21", -973932308, "foobar", -790332482,
                "a-little-bit-long-string", -985981536, "a-little-bit-longer-string", -1486304829,
                "lkjh234lh9fiuh90y23oiuhsafujhadof229phr9h19h89h8", -58897971, "abc", 479470107);
        vectors.forEach((k, v) -> assertEquals(v, Murmur2.hash(k.getBytes(StandardCharsets.UTF_8)), k));
        assertEquals(Murmur2.partition("user-1", 12), Murmur2.partition("user-1", 12));
        for (int i = 0; i < 1000; i++) {
            int p = Murmur2.partition("k" + i, 7);
            assertTrue(p >= 0 && p < 7);
        }
    }

    @Test
    void lzRoundTripsAndShrinksRepetitiveData() {
        SplittableRandom rnd = new SplittableRandom(1);
        for (int n : new int[] {0, 1, 3, 17, 300, 5000}) {
            byte[] random = new byte[n];
            for (int i = 0; i < n; i++) {
                random[i] = (byte) rnd.nextInt(256);
            }
            assertArrayEquals(random, Lz.decompress(Lz.compress(random)));
        }
        byte[] json = "{\"user\":\"user-1\",\"action\":\"view\"}".repeat(50).getBytes(StandardCharsets.UTF_8);
        byte[] packed = Lz.compress(json);
        assertArrayEquals(json, Lz.decompress(packed));
        assertTrue(packed.length < json.length / 5, "packed " + packed.length + " of " + json.length);
    }

    @Test
    void zipfIsSkewedAndDeterministic() {
        Zipf z = new Zipf(1000, 1.0);
        assertTrue(z.probability(1) > 10 * z.probability(100));
        SplittableRandom a = new SplittableRandom(5);
        SplittableRandom b = new SplittableRandom(5);
        for (int i = 0; i < 100; i++) {
            assertEquals(z.next(a), z.next(b));
        }
    }

    @Test
    void stickyNullKeysStayOnOnePartitionUntilTheBatchCloses() {
        Partitioner sticky = new Partitioner(Partitioner.NullKeys.STICKY, 3);
        int first = sticky.partition("t", null, 12);
        for (int i = 0; i < 10; i++) {
            assertEquals(first, sticky.partition("t", null, 12));
        }
        sticky.onBatchClosed("t", first, 12);
        assertNotEquals(first, sticky.partition("t", null, 12));
        Partitioner rr = new Partitioner(Partitioner.NullKeys.ROUND_ROBIN, 3);
        Set<Integer> seen = new HashSet<>();
        for (int i = 0; i < 12; i++) {
            seen.add(rr.partition("t", null, 12));
        }
        assertEquals(12, seen.size());
        assertEquals(Murmur2.partition("user-9", 12), rr.partition("t", "user-9", 12));
    }

    /** A producer whose requests the test answers by hand. */
    static final class Harness {
        final List<String> done = new ArrayList<>();
        final Producer producer;

        Harness(ProducerConfig cfg) {
            producer = new Producer(cfg, new Producer.Metadata() {
                @Override
                public int partitions(String topic) {
                    return 4;
                }

                @Override
                public int leader(TopicPartition tp) {
                    return 1;
                }
            }, 77, 1, (batch, res, now) -> batch.messages().forEach(m -> done.add(m.value() + ":" + res.error())));
        }

        void answer(ProduceRequest r, Errors error) {
            Map<Long, ProduceResult> m = new HashMap<>();
            for (Batch b : r.batches()) {
                m.put(b.id(), error == Errors.NONE ? new ProduceResult(Errors.NONE, 0, b.size() - 1, 0)
                        : ProduceResult.failed(error));
            }
            producer.onResponse(r.id(), m, 0);
        }
    }

    @Test
    void lingerHoldsABatchAndBatchSizeClosesIt() {
        Harness h = new Harness(ProducerConfig.defaults().withLinger(5 * MS).withBatchSize(1000));
        h.producer.send("t", "a", "1", null, 0);
        assertEquals(List.of(), h.producer.drain(4 * MS), "still lingering");
        assertEquals(5 * MS, h.producer.nextReadyMicros(4 * MS));
        List<ProduceRequest> rs = h.producer.drain(5 * MS);
        assertEquals(1, rs.size());
        for (int i = 0; i < 30; i++) {
            h.producer.send("t", "a", "x".repeat(40), null, 6 * MS);
        }
        List<ProduceRequest> full = h.producer.drain(6 * MS);
        assertEquals(1, full.size(), "a full batch goes without waiting for linger");
        assertTrue(full.get(0).batches().get(0).bytes() <= 1000);
    }

    @Test
    void oneRequestCarriesOneBatchPerPartitionForTheSameBroker() {
        Harness h = new Harness(ProducerConfig.defaults().withLinger(0));
        for (String k : List.of("a", "b", "c", "d", "e", "f")) {
            h.producer.send("t", k, k, null, 0);
        }
        List<ProduceRequest> rs = h.producer.drain(0);
        assertEquals(1, rs.size());
        assertEquals(6, rs.get(0).records());
        assertTrue(rs.get(0).batches().size() <= 4);
    }

    @Test
    void maxInFlightLimitsRequestsPerBroker() {
        Harness h = new Harness(ProducerConfig.defaults().withLinger(0).withMaxInFlight(2).withIdempotence(false));
        int requests = 0;
        for (int i = 0; i < 5; i++) {
            h.producer.send("t", "k", "v" + i, null, 0);
            requests += h.producer.drain(0).size();
        }
        assertEquals(2, requests);
        assertEquals(3, h.producer.queuedRecords());
    }

    @Test
    void retriableErrorsAreRetriedAndOthersFail() {
        Harness h = new Harness(ProducerConfig.defaults().withLinger(0).withRetries(1, 10 * MS));
        h.producer.send("t", "k", "v", null, 0);
        ProduceRequest r = h.producer.drain(0).get(0);
        h.answer(r, Errors.NOT_LEADER_OR_FOLLOWER);
        assertEquals(List.of(), h.done);
        assertEquals(List.of(), h.producer.drain(5 * MS), "retry backoff");
        ProduceRequest again = h.producer.drain(10 * MS).get(0);
        assertEquals(0, again.batches().get(0).firstSeq(), "a retry keeps its sequence number");
        h.answer(again, Errors.NOT_LEADER_OR_FOLLOWER);
        assertEquals(List.of("v:NOT_LEADER_OR_FOLLOWER"), h.done, "out of retries");
        assertEquals(1, h.producer.failedRecords());
    }

    @Test
    void acksZeroCompletesWithoutAnAnswer() {
        Harness h = new Harness(ProducerConfig.defaults().withLinger(0).withAcks(Acks.ZERO).withIdempotence(false));
        h.producer.send("t", "k", "v", null, 0);
        List<ProduceRequest> rs = h.producer.drain(0);
        assertEquals(1, rs.size());
        assertEquals(List.of("v:NONE"), h.done);
        assertEquals(List.of(), h.producer.outstanding());
    }

    @Test
    void compressionShrinksTheWireSizeOfABatch() {
        Harness h = new Harness(ProducerConfig.defaults().withLinger(0).withBatchSize(100_000));
        for (int i = 0; i < 50; i++) {
            h.producer.send("t", "same", "{\"user\":\"user-1\",\"action\":\"view\",\"n\":" + i + "}", null, 0);
        }
        Batch b = h.producer.drain(0).get(0).batches().get(0);
        assertEquals(50, b.size());
        assertTrue(b.wireBytes(true) < b.bytes() / 3, b.wireBytes(true) + " vs " + b.bytes());
        assertTrue(h.producer.bytesSent() < h.producer.uncompressedBytes());
    }
}
