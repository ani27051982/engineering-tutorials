package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.messagequeue.log.PartitionLog;
import com.tutorials.messagequeue.log.RetentionPolicy;
import com.tutorials.messagequeue.log.TopicPartition;
import com.tutorials.messagequeue.replication.Acks;
import com.tutorials.messagequeue.replication.KeyValue;
import com.tutorials.messagequeue.replication.LogEntry;
import com.tutorials.messagequeue.replication.ProduceResult;
import com.tutorials.messagequeue.replication.ReplicatedPartition;
import com.tutorials.messagequeue.replication.ReplicationCluster;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Named regressions of the replication and indexing code: each test is a bug that is
 * easy to write and hard to notice.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class ReplicationBugRegressionTest {

    private final AtomicLong now = new AtomicLong();

    private static ProduceResult append(ReplicatedPartition p, String v) {
        return p.append(ReplicatedPartition.ANY_BROKER, Acks.LEADER, -1, (short) 0, 0, List.of(new KeyValue(null, v)), 0);
    }

    @Test
    void bugHighWatermarkCountedAFollowerThatLeftTheIsr() {
        ReplicationCluster c = new ReplicationCluster(3, now::get);
        ReplicatedPartition p = c.createTopic("t", 1, 3, 1, false, 100).getFirst();
        c.crash(2); // out of the ISR, its stale fetch offset 0 must no longer hold the HW back
        append(p, "a");
        p.followerFetch(1, 0, 10);
        p.followerFetch(1, 0, 10);
        assertEquals(1, p.highWatermark());
    }

    @Test
    void bugFollowerTruncatedToItsOwnStaleHighWatermarkInsteadOfTheEpochBoundary() {
        // Broker 2 has a and b (both committed on the leader), but its own HW still says 1
        // because HWs reach followers one fetch late. After a clean failover to broker 1,
        // truncating to that HW would throw away committed b and fetch it again; with
        // leader epochs it keeps b.
        ReplicationCluster c = new ReplicationCluster(3, now::get);
        ReplicatedPartition p = c.createTopic("t", 1, 3, 2, false, 100).getFirst();
        for (String v : List.of("a", "b")) {
            append(p, v);
            p.followerFetch(1, 0, 10);
            p.followerFetch(2, 0, 10);
        }
        p.followerFetch(2, 0, 10); // broker 2 reports first and hears HW 1 ...
        p.followerFetch(1, 0, 10); // ... broker 1's report moves the HW to 2
        assertEquals(2, p.highWatermark());
        assertEquals(1, p.log(2).highWatermark(), "broker 2 has not heard HW 2 yet");
        c.crash(0);
        assertEquals(0, p.followerFetch(2, 0, 10), "kept b: nothing to copy again (truncating to HW 1 would)");
        assertEquals(List.of("a", "b"), p.log(2).values());
    }

    @Test
    void bugDivergentTailOfTheOldLeaderSurvivedItsReturn() {
        ReplicationCluster c = new ReplicationCluster(3, now::get);
        ReplicatedPartition p = c.createTopic("t", 1, 3, 1, false, 100).getFirst();
        c.produce("t", null, "a", Acks.ALL, -1, (short) 0, 0);
        append(p, "ghost"); // acks=1, never replicated
        c.crash(0);
        c.produce("t", null, "real", Acks.ALL, -1, (short) 0, 0); // same offset 1, epoch 1
        c.restart(0, false);
        c.replicate();
        List<LogEntry> mine = p.log(0).entries();
        assertEquals(List.of("a", "real"), p.log(0).values());
        assertEquals(1, mine.get(1).leaderEpoch());
    }

    @Test
    void bugConsumerReadPastTheHighWatermarkAndSawARecordThatLaterVanished() {
        ReplicationCluster c = new ReplicationCluster(3, now::get);
        ReplicatedPartition p = c.createTopic("t", 1, 3, 1, false, 100).getFirst();
        append(p, "uncommitted");
        assertTrue(p.consumerFetch(0, 10).isEmpty(), "a consumer must not see it ...");
        c.crash(0);
        assertTrue(p.consumerFetch(0, 10).isEmpty(), "... because after the failover it never existed");
    }

    @Test
    void bugIdempotentRetryOfABatchSplitAcrossTwoFetchesWasRefusedOnTheNewLeader() {
        ReplicationCluster c = new ReplicationCluster(3, now::get);
        ReplicatedPartition p = c.createTopic("t", 1, 3, 1, false, 100).getFirst();
        List<KeyValue> batch = List.of(new KeyValue(null, "x"), new KeyValue(null, "y"), new KeyValue(null, "z"));
        assertTrue(p.append(ReplicatedPartition.ANY_BROKER, Acks.LEADER, 5, (short) 0, 0, batch, 0).ok());
        p.followerFetch(1, 0, 2); // the batch arrives on broker 1 in two pieces
        p.followerFetch(1, 0, 2);
        c.crash(0);
        ProduceResult retry = p.append(ReplicatedPartition.ANY_BROKER, Acks.LEADER, 5, (short) 0, 0, batch, 0);
        assertTrue(retry.duplicate(), "producer state must rebuild batches, not single records");
        assertEquals(3, p.logEndOffset());
    }

    @Test
    void bugIndexEntryPointedAtTheWrongBytePosition() {
        PartitionLog log = new PartitionLog(new TopicPartition("t", 0), RetentionPolicy.keepForever(1_000_000), 20);
        for (int i = 0; i < 50; i++) {
            log.append(null, "v".repeat(1 + i % 7), i);
        }
        long expected = 0;
        for (int o = 0; o < 50; o++) {
            assertEquals(expected, log.lookup(o).position(), "offset " + o);
            expected += 1 + o % 7;
        }
        for (long[] e : log.segments().getFirst().offsetIndexEntries()) {
            assertEquals(log.lookup(e[0]).position(), e[1]);
            assertEquals(0, log.lookup(e[0]).recordsScanned());
        }
    }
}
