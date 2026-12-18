package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.kafka.broker.Acks;
import com.tutorials.kafka.broker.Cluster;
import com.tutorials.kafka.broker.Errors;
import com.tutorials.kafka.broker.ProduceResult;
import com.tutorials.kafka.core.Message;
import com.tutorials.kafka.core.TopicPartition;
import com.tutorials.kafka.log.LogConfig;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Replication: the high watermark, the ISR, acks, elections, idempotent sequence checks.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ClusterTest {

    private static final long SEC = 1_000_000;
    private static final TopicPartition TP = new TopicPartition("t", 0);

    static List<Message> msgs(int from, int n) {
        List<Message> out = new ArrayList<>();
        for (int i = from; i < from + n; i++) {
            out.add(new Message("k" + i, "v" + i, 0));
        }
        return out;
    }

    private static Cluster cluster(int minIsr, Cluster.Config cfg) {
        Cluster c = new Cluster(3, cfg);
        c.createTopic("t", 1, 3, minIsr, LogConfig.defaults());
        return c;
    }

    @Test
    void replicasArePlacedRoundRobinAndTheFirstIsLeader() {
        Cluster c = new Cluster(3, Cluster.Config.defaults());
        c.createTopic("t", 3, 3, 2, LogConfig.defaults());
        assertEquals(1, c.leaderOf(new TopicPartition("t", 0)));
        assertEquals(2, c.leaderOf(new TopicPartition("t", 1)));
        assertEquals(List.of(3, 1, 2), c.state(new TopicPartition("t", 2)).replicas());
        assertThrows(IllegalArgumentException.class, () -> c.createTopic("x", 1, 4, 1, LogConfig.defaults()));
        assertThrows(IllegalStateException.class, () -> c.createTopic("t", 1, 3, 1, LogConfig.defaults()));
    }

    @Test
    void highWatermarkIsTheSmallestLogEndInTheIsr() {
        Cluster c = cluster(2, Cluster.Config.defaults());
        ProduceResult r = c.produce(1, TP, msgs(0, 10), Acks.ALL, -1, -1, 0);
        assertEquals(Errors.NONE, r.error());
        assertEquals(0, c.state(TP).highWatermark());
        assertEquals(Cluster.Commit.WAITING, c.commitStatus(TP, r.lastOffset(), r.leaderEpoch()));
        assertEquals(0, c.fetch(TP, 0, 100).size(), "consumers only see committed records");
        c.followerFetch(TP, 2, 0); // copies 0..9, leader still thinks broker 2 is at 0
        assertEquals(0, c.state(TP).highWatermark());
        c.replicate(TP, 0);
        assertEquals(10, c.state(TP).highWatermark());
        assertEquals(Cluster.Commit.COMMITTED, c.commitStatus(TP, r.lastOffset(), r.leaderEpoch()));
        assertEquals(10, c.fetch(TP, 0, 100).size());
    }

    @Test
    void produceToAFollowerIsRefused() {
        Cluster c = cluster(2, Cluster.Config.defaults());
        assertEquals(Errors.NOT_LEADER_OR_FOLLOWER, c.produce(2, TP, msgs(0, 1), Acks.ONE, -1, -1, 0).error());
    }

    @Test
    void laggingFollowersLeaveTheIsrAndMinInsyncRefusesAcksAll() {
        Cluster c = cluster(2, Cluster.Config.defaults().withLagMax(2 * SEC));
        c.produce(1, TP, msgs(0, 5), Acks.ALL, -1, -1, 0);
        c.replicate(TP, 0);
        c.pauseReplication(3, true);
        c.produce(1, TP, msgs(5, 5), Acks.ALL, -1, -1, SEC);
        c.replicate(TP, SEC);
        assertEquals(0, c.checkIsr(2 * SEC), "not lagging long enough yet");
        assertEquals(1, c.checkIsr(4 * SEC));
        assertEquals(List.of(1, 2), new ArrayList<>(c.state(TP).isr()));
        assertEquals(10, c.state(TP).highWatermark(), "the HW no longer waits for broker 3");
        c.pauseReplication(2, true);
        c.produce(1, TP, msgs(10, 1), Acks.ONE, -1, -1, 4 * SEC);
        c.checkIsr(7 * SEC);
        assertEquals(List.of(1), new ArrayList<>(c.state(TP).isr()));
        assertEquals(Errors.NOT_ENOUGH_REPLICAS, c.produce(1, TP, msgs(11, 1), Acks.ALL, -1, -1, 7 * SEC).error());
        assertEquals(Errors.NONE, c.produce(1, TP, msgs(11, 1), Acks.ONE, -1, -1, 7 * SEC).error());
        c.pauseReplication(2, false);
        c.pauseReplication(3, false);
        c.replicate(TP, 8 * SEC);
        assertEquals(List.of(1, 2, 3), new ArrayList<>(c.state(TP).isr()), "caught-up followers rejoin");
        assertEquals(0, c.underReplicated());
        assertEquals(2, c.isrExpands());
    }

    @Test
    void cleanElectionPicksAnIsrMemberAndTheOldLeaderTruncatesOnReturn() {
        Cluster c = cluster(2, Cluster.Config.defaults());
        c.produce(1, TP, msgs(0, 6), Acks.ONE, -1, -1, 0);
        c.replicate(TP, 0);
        c.produce(1, TP, msgs(6, 4), Acks.ONE, -1, -1, 0); // acked with acks=1, not replicated
        c.crashBroker(1, SEC);
        assertEquals(2, c.leaderOf(TP));
        assertEquals(1, c.state(TP).leaderEpoch());
        assertEquals(6, c.leaderLog(TP).logEndOffset());
        c.restartBroker(1, 2 * SEC);
        assertEquals(4, c.truncatedRecords());
        assertEquals(6, c.log(1, TP).logEndOffset());
        c.produce(2, TP, msgs(100, 1), Acks.ALL, -1, -1, 2 * SEC);
        c.replicate(TP, 2 * SEC);
        assertEquals("v100", c.log(1, TP).recordAt(6).value(), "the old leader follows the new history");
    }

    @Test
    void withoutUncleanElectionTheLastIsrMemberHoldsThePartitionOffline() {
        Cluster c = cluster(1, Cluster.Config.defaults().withLagMax(SEC));
        c.produce(1, TP, msgs(0, 5), Acks.ALL, -1, -1, 0);
        c.pauseReplication(2, true);
        c.pauseReplication(3, true);
        c.checkIsr(3 * SEC);
        c.crashBroker(1, 3 * SEC);
        assertEquals(-1, c.leaderOf(TP));
        assertEquals(1, c.offline());
        assertThrows(IllegalStateException.class, () -> c.fetch(TP, 0, 10));
        c.restartBroker(1, 10 * SEC);
        assertEquals(1, c.leaderOf(TP));
        assertEquals(5, c.leaderLog(TP).logEndOffset());
        assertEquals(0, c.uncleanElections());
    }

    @Test
    void uncleanElectionKeepsThePartitionUpButLosesCommittedRecords() {
        Cluster c = cluster(1, Cluster.Config.defaults().withLagMax(SEC).withUnclean(true));
        c.produce(1, TP, msgs(0, 5), Acks.ALL, -1, -1, 0);
        c.replicate(TP, 0);
        c.pauseReplication(2, true);
        c.pauseReplication(3, true);
        c.produce(1, TP, msgs(5, 5), Acks.ALL, -1, -1, 0);
        c.checkIsr(3 * SEC);
        assertEquals(10, c.state(TP).highWatermark(), "committed with an ISR of one");
        c.pauseReplication(2, false);
        c.crashBroker(1, 3 * SEC);
        assertEquals(2, c.leaderOf(TP));
        assertEquals(1, c.uncleanElections());
        assertEquals(5, c.leaderLog(TP).logEndOffset());
    }

    @Test
    void idempotentSequencesRejectGapsAndAnswerDuplicatesWithoutWriting() {
        Cluster c = cluster(2, Cluster.Config.defaults());
        long pid = c.initProducerId();
        assertEquals(Errors.NONE, c.produce(1, TP, msgs(0, 3), Acks.ALL, pid, 0, 0).error());
        assertEquals(Errors.OUT_OF_ORDER_SEQUENCE, c.produce(1, TP, msgs(5, 2), Acks.ALL, pid, 5, 0).error());
        ProduceResult dup = c.produce(1, TP, msgs(0, 3), Acks.ALL, pid, 0, 0);
        assertEquals(Errors.DUPLICATE_SEQUENCE, dup.error());
        assertTrue(dup.written());
        assertEquals(0, dup.baseOffset());
        assertEquals(3, c.leaderLog(TP).logEndOffset());
        assertEquals(Errors.NONE, c.produce(1, TP, msgs(3, 2), Acks.ALL, pid, 3, 0).error());
        assertFalse(Errors.DUPLICATE_SEQUENCE.retriable());
        assertTrue(Errors.OUT_OF_ORDER_SEQUENCE.retriable());
    }

    @Test
    void aNewLeaderRebuildsProducerStateFromItsLog() {
        Cluster c = cluster(2, Cluster.Config.defaults());
        long pid = c.initProducerId();
        c.produce(1, TP, msgs(0, 4), Acks.ALL, pid, 0, 0);
        c.replicate(TP, 0);
        c.crashBroker(1, SEC);
        assertEquals(Errors.DUPLICATE_SEQUENCE, c.produce(2, TP, msgs(0, 4), Acks.ALL, pid, 0, SEC).error());
        assertEquals(Errors.NONE, c.produce(2, TP, msgs(4, 1), Acks.ALL, pid, 4, SEC).error());
    }

    @Test
    void addingPartitionsOnlyGrows() {
        Cluster c = cluster(2, Cluster.Config.defaults());
        c.addPartitions("t", 4);
        assertEquals(4, c.topic("t").partitions());
        assertThrows(IllegalArgumentException.class, () -> c.addPartitions("t", 2));
    }
}
