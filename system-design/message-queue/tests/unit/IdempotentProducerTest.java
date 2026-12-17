package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.messagequeue.replication.Acks;
import com.tutorials.messagequeue.replication.KeyValue;
import com.tutorials.messagequeue.replication.ProduceError;
import com.tutorials.messagequeue.replication.ProduceResult;
import com.tutorials.messagequeue.replication.ProducerClient;
import com.tutorials.messagequeue.replication.ProducerClient.Batch;
import com.tutorials.messagequeue.replication.ProducerClient.Fault;
import com.tutorials.messagequeue.replication.ReplicatedPartition;
import com.tutorials.messagequeue.replication.ReplicationCluster;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The idempotent producer: producer id plus sequence numbers drop duplicates on retry and
 * keep order with several requests in flight.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class IdempotentProducerTest {

    private final ReplicationCluster cluster = new ReplicationCluster(3, () -> 0);
    private final ReplicatedPartition p = cluster.createTopic("t", 1, 3, 2, false, 1_000).getFirst();

    private ProduceResult append(long pid, short epoch, int seq, String... values) {
        List<KeyValue> batch = java.util.Arrays.stream(values).map(v -> new KeyValue(null, v)).toList();
        return p.append(ReplicatedPartition.ANY_BROKER, Acks.LEADER, pid, epoch, seq, batch, 0);
    }

    @Test
    void lostResponseMakesAPlainProducerWriteTwice() {
        ProducerClient plain = new ProducerClient(cluster, "t", 0, Acks.LEADER, false, 1);
        plain.send("A");
        plain.deliver(plain.dispatch().getFirst(), Fault.RESPONSE_LOST);
        plain.deliver(plain.dispatch().getFirst(), Fault.NONE);
        assertEquals(List.of("A", "A"), p.log(0).values());
    }

    @Test
    void lostResponseIsDedupedForTheIdempotentProducer() {
        ProducerClient idem = new ProducerClient(cluster, "t", 0, Acks.LEADER, true, 5);
        idem.send("A");
        assertEquals(ProduceError.REQUEST_TIMED_OUT,
                idem.deliver(idem.dispatch().getFirst(), Fault.RESPONSE_LOST).error());
        ProduceResult retry = idem.deliver(idem.dispatch().getFirst(), Fault.NONE);
        assertTrue(retry.duplicate());
        assertEquals(0, retry.offset(), "the original offset comes back");
        assertEquals(List.of("A"), p.log(0).values());
        assertEquals(List.of("A"), idem.acked());
    }

    @Test
    void twoInFlightWithoutIdempotenceReorderAfterARetry() {
        ProducerClient plain = new ProducerClient(cluster, "t", 0, Acks.LEADER, false, 2);
        plain.send("A");
        plain.send("B");
        List<Batch> wire = plain.dispatch();
        assertEquals(2, wire.size());
        plain.deliver(wire.get(0), Fault.REQUEST_LOST);
        plain.deliver(wire.get(1), Fault.NONE);
        plain.deliver(plain.dispatch().getFirst(), Fault.NONE);
        assertEquals(List.of("B", "A"), p.log(0).values(), "order broken");
    }

    @Test
    void oneInFlightKeepsOrderWithoutIdempotenceButSendsOneAtATime() {
        ProducerClient plain = new ProducerClient(cluster, "t", 0, Acks.LEADER, false, 1);
        plain.send("A");
        plain.send("B");
        List<Batch> wire = plain.dispatch();
        assertEquals(1, wire.size(), "B waits until A is answered");
        plain.deliver(wire.getFirst(), Fault.REQUEST_LOST);
        plain.deliver(plain.dispatch().getFirst(), Fault.NONE);
        plain.deliver(plain.dispatch().getFirst(), Fault.NONE);
        assertEquals(List.of("A", "B"), p.log(0).values());
    }

    @Test
    void idempotenceKeepsOrderWithSeveralInFlight() {
        ProducerClient idem = new ProducerClient(cluster, "t", 0, Acks.LEADER, true, 5);
        for (String v : List.of("A", "B", "C")) {
            idem.send(v);
        }
        List<Batch> wire = idem.dispatch();
        assertEquals(3, wire.size());
        idem.deliver(wire.get(0), Fault.REQUEST_LOST);
        assertEquals(ProduceError.OUT_OF_ORDER_SEQUENCE, idem.deliver(wire.get(1), Fault.NONE).error());
        assertEquals(ProduceError.OUT_OF_ORDER_SEQUENCE, idem.deliver(wire.get(2), Fault.NONE).error());
        assertTrue(p.log(0).values().isEmpty(), "nothing was appended out of order");
        for (Batch b : idem.dispatch()) {
            assertTrue(idem.deliver(b, Fault.NONE).ok());
        }
        assertEquals(List.of("A", "B", "C"), p.log(0).values());
    }

    @Test
    void dedupeSurvivesALeaderFailoverBecauseProducerStateIsRebuiltFromTheLog() {
        long pid = cluster.initProducerId();
        assertTrue(cluster.produce("t", null, "A", Acks.ALL, pid, (short) 0, 0).ok()); // replicated to 1 and 2
        cluster.crash(0);
        ProduceResult retry = cluster.produce("t", null, "A", Acks.ALL, pid, (short) 0, 0);
        assertTrue(retry.duplicate(), "new leader 1 knows producer " + pid + " already wrote sequence 0");
        assertEquals(List.of("A"), p.log(1).values());
    }

    @Test
    void sequenceRulesAndProducerEpochFencing() {
        assertEquals(ProduceError.OUT_OF_ORDER_SEQUENCE, append(7, (short) 0, 3, "x").error(), "must start at 0");
        assertTrue(append(7, (short) 0, 0, "a", "b").ok()); // sequences 0, 1
        assertEquals(ProduceError.OUT_OF_ORDER_SEQUENCE, append(7, (short) 0, 3, "d").error(), "gap: 2 missing");
        assertTrue(append(7, (short) 0, 0, "a", "b").duplicate(), "same batch again");
        assertTrue(append(7, (short) 1, 0, "c").ok(), "a new producer instance (epoch 1) starts over");
        ProduceResult zombie = append(7, (short) 0, 2, "late");
        assertEquals(ProduceError.INVALID_PRODUCER_EPOCH, zombie.error());
        assertFalse(zombie.error().retriable(), "a fenced producer must stop, not retry");
        assertEquals(List.of("a", "b", "c"), p.log(0).values());
    }

    @Test
    void onlyTheLastFiveBatchesAreRemembered() {
        for (int seq = 0; seq < 6; seq++) {
            assertTrue(append(9, (short) 0, seq, "v" + seq).ok());
        }
        assertTrue(append(9, (short) 0, 5, "v5").duplicate());
        assertTrue(append(9, (short) 0, 1, "v1").duplicate());
        assertEquals(ProduceError.OUT_OF_ORDER_SEQUENCE, append(9, (short) 0, 0, "v0").error(),
                "too old to recognise: refused rather than written twice");
    }

    @Test
    void inFlightLimitIsKafkasOneToFive() {
        assertThrows(IllegalArgumentException.class, () -> new ProducerClient(cluster, "t", 0, Acks.ALL, true, 6));
        assertThrows(IllegalArgumentException.class, () -> new ProducerClient(cluster, "t", 0, Acks.ALL, true, 0));
    }
}
