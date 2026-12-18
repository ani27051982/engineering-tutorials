package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.kafka.broker.Acks;
import com.tutorials.kafka.broker.Cluster;
import com.tutorials.kafka.consumer.Assignor;
import com.tutorials.kafka.consumer.GroupCoordinator;
import com.tutorials.kafka.consumer.OffsetStore;
import com.tutorials.kafka.core.Message;
import com.tutorials.kafka.core.Murmur2;
import com.tutorials.kafka.core.TopicPartition;
import com.tutorials.kafka.examples.Scenarios;
import com.tutorials.kafka.log.LogConfig;
import com.tutorials.kafka.log.OffsetOutOfRangeException;
import com.tutorials.kafka.log.PartitionLog;
import com.tutorials.kafka.sim.Fault;
import com.tutorials.kafka.sim.Result;
import com.tutorials.kafka.sim.Settings;
import com.tutorials.kafka.sim.World;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * One test per bug the lesson shows. Each test names the bug, reproduces it with the unsafe
 * setting, and checks that the fix removes it.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BugRegressionTest {

    private static final long SEC = 1_000_000;
    private static final TopicPartition TP = new TopicPartition("t", 0);

    private static List<Message> msgs(int from, int n) {
        List<Message> out = new ArrayList<>();
        for (int i = from; i < from + n; i++) {
            out.add(new Message("k" + i, "v" + i, 0));
        }
        return out;
    }

    @Test
    void bugRetriesWithoutIdempotenceReorderedAKey() {
        Map<String, Object> bug = Scenarios.reorder(false);
        assertEquals(List.of("0 paid", "1 created", "2 shipped"), bug.get("partitionLog"));
        assertEquals(false, bug.get("orderKept"));
        Map<String, Object> fixed = Scenarios.reorder(true);
        assertEquals(List.of("0 created", "1 paid", "2 shipped"), fixed.get("partitionLog"));
        assertEquals(true, fixed.get("orderKept"));
    }

    @Test
    void bugLostResponseRetryWroteDuplicate() {
        assertEquals(2, ((List<?>) Scenarios.lostResponse(false).get("partitionLog")).size());
        assertEquals(1, ((List<?>) Scenarios.lostResponse(true).get("partitionLog")).size());
    }

    private static long ackedButLost(Acks acks) {
        Cluster c = new Cluster(3, Cluster.Config.defaults());
        c.createTopic("t", 1, 3, 2, LogConfig.defaults());
        c.produce(1, TP, msgs(0, 6), acks, -1, -1, 0);
        c.replicate(TP, 0);
        var r = c.produce(1, TP, msgs(6, 4), acks, -1, -1, 0);
        long acked = acks == Acks.ALL && c.commitStatus(TP, r.lastOffset(), r.leaderEpoch())
                != Cluster.Commit.COMMITTED ? 6 : 10;
        c.crashBroker(1, SEC);
        return acked - c.leaderLog(TP).logEndOffset();
    }

    @Test
    void bugAcksOneLostAcknowledgedWritesOnFailover() {
        assertEquals(4, ackedButLost(Acks.ONE));
        assertEquals(4, ackedButLost(Acks.ZERO));
        assertEquals(0, ackedButLost(Acks.ALL), "acks=all only acknowledges what the ISR holds");
    }

    private static long uncleanLoss(boolean unclean) {
        Cluster c = new Cluster(3, Cluster.Config.defaults().withLagMax(SEC).withUnclean(unclean));
        c.createTopic("t", 1, 3, 1, LogConfig.defaults());
        c.produce(1, TP, msgs(0, 5), Acks.ALL, -1, -1, 0);
        c.replicate(TP, 0);
        c.pauseReplication(2, true);
        c.pauseReplication(3, true);
        c.produce(1, TP, msgs(5, 5), Acks.ALL, -1, -1, 0);
        c.checkIsr(3 * SEC);
        long committed = c.state(TP).highWatermark();
        c.crashBroker(1, 3 * SEC);
        c.restartBroker(1, 10 * SEC);
        return committed - c.leaderLog(TP).logEndOffset();
    }

    @Test
    void bugUncleanElectionLostCommittedRecords() {
        assertEquals(5, uncleanLoss(true));
        assertEquals(0, uncleanLoss(false), "clean election waits for the last ISR member instead");
    }

    private static Result commitRun(boolean before) {
        Settings s = new Settings();
        s.ratePerSec = 3_600; // consumers 90% busy, so polls return big batches
        s.durationMicros = 6 * SEC;
        s.drainMicros = 4 * SEC;
        s.processingMicros = 1_500;
        s.commitBeforeProcessing = before;
        s.faults.add(Fault.at(2_000, Fault.Kind.CRASH_CONSUMER, 1));
        s.faults.add(Fault.at(2_500, Fault.Kind.RESTART_CONSUMER, 1));
        s.faults.add(Fault.at(4_000, Fault.Kind.CRASH_CONSUMER, 3));
        s.faults.add(Fault.at(4_500, Fault.Kind.RESTART_CONSUMER, 3));
        return new World(s).run();
    }

    @Test
    void bugCommitBeforeProcessingLostRecordsOnCrash() {
        Result atMostOnce = commitRun(true);
        assertTrue(atMostOnce.backlog() > 0, "records committed but never processed");
        assertEquals(0, atMostOnce.duplicatesProcessed());
        Result atLeastOnce = commitRun(false);
        assertEquals(0, atLeastOnce.backlog());
        assertTrue(atLeastOnce.duplicatesProcessed() > 0, "the price: some records are processed twice");
    }

    @Test
    void bugOffsetOutOfRangeAfterRetentionSkippedRecords() {
        PartitionLog log = new PartitionLog(LogConfig.defaults().withSegmentBytes(200).withRetention(10 * SEC, -1));
        for (int i = 0; i < 40; i++) {
            log.append("k", "v" + i, i * SEC, -1, -1, 0, i * SEC);
        }
        log.enforceRetention(40 * SEC);
        long committed = 3;
        long resumeAt;
        try {
            log.read(committed, 10, log.logEndOffset());
            resumeAt = committed;
        } catch (OffsetOutOfRangeException e) {
            resumeAt = e.logStart();
        }
        assertTrue(resumeAt - committed > 10, "a lagging consumer silently skips " + (resumeAt - committed));
    }

    @Test
    void bugAddingPartitionsMovedKeys() {
        int moved = 0;
        for (int i = 0; i < 10_000; i++) {
            if (Murmur2.partition("user-" + i, 6) != Murmur2.partition("user-" + i, 8)) {
                moved++;
            }
        }
        assertTrue(moved > 7_000, "moved " + moved);
    }

    @Test
    void bugZombieConsumerCommitOverwroteNewOwner() {
        GroupCoordinator c = new GroupCoordinator("g", Assignor.named("range"), GroupCoordinator.Protocol.EAGER,
                SEC, 10 * SEC, () -> List.of(TP), new OffsetStore());
        c.join("old", List.of(), 0);
        c.expire(2 * SEC); // "old" paused (a long GC) and missed its heartbeats
        c.join("new", List.of(), 2 * SEC);
        assertTrue(c.commit("new", Map.of(TP, 500L), 3 * SEC));
        assertFalse(c.commit("old", Map.of(TP, 100L), 3 * SEC), "the zombie wakes up and commits stale offsets");
        assertEquals(500, c.committed(TP));
    }

    private static World scaleOut(GroupCoordinator.Protocol protocol, String assignor) {
        Settings s = new Settings();
        s.ratePerSec = 3_000;
        s.durationMicros = 5 * SEC;
        s.drainMicros = SEC;
        s.processingMicros = 1_500;
        s.protocol = protocol;
        s.assignor = assignor;
        s.faults.add(Fault.at(3_000, Fault.Kind.ADD_CONSUMER, 6));
        World w = new World(s);
        w.run();
        return w;
    }

    @Test
    void bugEagerRebalanceStoppedEveryPartition() {
        assertEquals(12, scaleOut(GroupCoordinator.Protocol.EAGER, "range").pauseEpisodes());
        assertEquals(1, scaleOut(GroupCoordinator.Protocol.COOPERATIVE, "cooperative-sticky").pauseEpisodes());
    }

    @Test
    void bugIdempotentRetryRefusedForeverAfterFailover() {
        // Before the fix a batch written on the old leader could fall out of the new leader's
        // five-batch window and be refused as out of order until the delivery timeout.
        for (Result r : Scenarios.cachedResults()) {
            assertEquals(0, r.failed(), r.config());
            assertEquals(r.produced(), r.acked(), r.config());
        }
    }
}
