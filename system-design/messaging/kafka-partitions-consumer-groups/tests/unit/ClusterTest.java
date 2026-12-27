package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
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

    @Test
    void aReturningReplicaKeepsOnlyWhatTheNewLeaderAlsoHas() {
        Cluster c = cluster(2, Cluster.Config.defaults());
        c.produce(1, TP, msgs(0, 90), Acks.ALL, -1, -1, 0);
        c.replicate(TP, 0);
        c.produce(1, TP, msgs(90, 10), Acks.ALL, -1, -1, 0); // never acknowledged:
        c.followerFetch(TP, 2, 0); // broker 2 copies them, broker 3 has not fetched yet
        c.crashBroker(1, SEC);
        c.crashBroker(2, 2 * SEC); // leaders 1, 2, 3: broker 3 never saw the epoch of broker 2
        assertEquals(90, c.leaderLog(TP).logEndOffset());
        c.restartBroker(1, 3 * SEC);
        assertEquals(90, c.log(1, TP).logEndOffset());
        assertEquals(0, c.uncleanElections());
        ProduceResult r = c.produce(3, TP, msgs(200, 5), Acks.ALL, -1, -1, 3 * SEC);
        assertEquals(Errors.NOT_ENOUGH_REPLICAS, r.error(), "broker 1 has not caught up yet");
        c.replicate(TP, 3 * SEC);
        r = c.produce(3, TP, msgs(200, 5), Acks.ALL, -1, -1, 3 * SEC);
        c.replicate(TP, 3 * SEC);
        assertEquals(Cluster.Commit.COMMITTED, c.commitStatus(TP, r.lastOffset(), r.leaderEpoch()));
        c.crashBroker(3, 4 * SEC);
        assertEquals(1, c.leaderOf(TP));
        assertEquals("v200", c.fetch(TP, 90, 1).get(0).value(), "the acknowledged records are on broker 1");
    }

    @Test
    void aReplicaWithNothingInCommonCopiesTheLeadersLog() {
        Cluster c = new Cluster(3, Cluster.Config.defaults().withLagMax(SEC).withUnclean(true));
        c.createTopic("t", 1, 3, 1, LogConfig.defaults().withSegmentBytes(100).withRetention(SEC, -1));
        c.pauseReplication(2, true);
        c.pauseReplication(3, true);
        c.produce(1, TP, msgs(0, 50), Acks.ALL, -1, -1, 0);
        c.checkIsr(3 * SEC);
        c.maintain(3 * SEC);
        assertTrue(c.leaderLog(TP).logStartOffset() > 0, "retention deleted the first segments");
        c.crashBroker(1, 3 * SEC); // unclean: broker 2 leads with an empty log
        c.produce(2, TP, msgs(50, 2), Acks.ONE, -1, -1, 4 * SEC);
        c.restartBroker(1, 5 * SEC);
        assertEquals(0, c.log(1, TP).logEndOffset());
        c.replicate(TP, 5 * SEC);
        assertEquals("v50", c.log(1, TP).recordAt(0).value());
        assertEquals(List.of(1, 2), c.state(TP).isr());
    }

    @Test
    void replicateGoesOnUntilEveryFollowerHasReportedTheLogEnd() {
        Cluster c = cluster(2, new Cluster.Config(SEC, false, 10));
        ProduceResult r = c.produce(1, TP, msgs(0, 101), Acks.ALL, -1, -1, 0); // eleven fetches
        c.replicate(TP, 0);
        assertEquals(Cluster.Commit.COMMITTED, c.commitStatus(TP, r.lastOffset(), r.leaderEpoch()));
        assertEquals(101, c.state(TP).highWatermark());
        c.pauseReplication(2, true);
        c.produce(1, TP, msgs(101, 50), Acks.ONE, -1, -1, 0);
        c.replicate(TP, 0); // a stalled follower must not keep it from ending
        assertEquals(101, c.log(2, TP).logEndOffset());
        assertEquals(151, c.log(3, TP).logEndOffset());
    }

    @Test
    void acksAllIsNotAnsweredWhenTheIsrShrinksToTheLeaderBeforeTheCopy() {
        Cluster c = cluster(2, Cluster.Config.defaults());
        ProduceResult r = c.produce(1, TP, msgs(0, 1), Acks.ALL, -1, -1, 0);
        c.crashBroker(2, SEC);
        c.crashBroker(3, SEC); // the only copy is on broker 1, and min.insync.replicas is 2
        assertEquals(Cluster.Commit.NOT_ENOUGH_REPLICAS_AFTER_APPEND,
                c.commitStatus(TP, r.lastOffset(), r.leaderEpoch()));
    }

    @Test
    void aBatchThatWasCopiedHalfIsCompletedByTheRetryOnTheNewLeader() {
        Cluster c = cluster(1, new Cluster.Config(SEC, false, 3));
        long pid = c.initProducerId();
        c.produce(1, TP, msgs(0, 5), Acks.ALL, pid, 0, 0);
        c.followerFetch(TP, 2, 0); // copies three of the five records
        c.crashBroker(1, SEC);
        assertEquals(3, c.leaderLog(TP).logEndOffset());
        ProduceResult retry = c.produce(2, TP, msgs(0, 5), Acks.ALL, pid, 0, SEC);
        assertEquals(Errors.NONE, retry.error());
        assertEquals(0, retry.baseOffset());
        assertEquals(4, retry.lastOffset());
        assertEquals(5, c.leaderLog(TP).recordCount());
        assertEquals(Errors.DUPLICATE_SEQUENCE, c.produce(2, TP, msgs(0, 5), Acks.ALL, pid, 0, SEC).error());
    }

    @Test
    void aBatchInTwoPiecesIsKnownWhenItsRetryComesAgain() {
        Cluster c = cluster(1, new Cluster.Config(SEC, false, 3));
        long pid = c.initProducerId();
        c.produce(1, TP, msgs(0, 5), Acks.ALL, pid, 0, 0);
        c.followerFetch(TP, 2, 0); // copies three of the five records
        c.crashBroker(1, SEC);
        c.produce(2, TP, msgs(100, 2), Acks.ALL, c.initProducerId(), 0, SEC); // offsets 3 and 4
        c.produce(2, TP, msgs(0, 5), Acks.ALL, pid, 0, SEC); // the rest: offsets 5 and 6
        for (int i = 1; i < 5; i++) { // the other four batches a producer may have in flight
            c.produce(2, TP, msgs(100 + i, 1), Acks.ONE, -1, -1, SEC); // no two of them side by side
            c.produce(2, TP, msgs(5 * i, 5), Acks.ALL, pid, 5 * i, SEC);
        }
        long end = c.leaderLog(TP).logEndOffset();
        ProduceResult again = c.produce(2, TP, msgs(0, 5), Acks.ALL, pid, 0, SEC); // the answer got lost
        assertEquals(Errors.DUPLICATE_SEQUENCE, again.error());
        assertEquals(0, again.baseOffset());
        assertEquals(6, again.lastOffset());
        assertEquals(end, c.leaderLog(TP).logEndOffset());
    }

    @Test
    void aReplicaOfACompactedLogKnowsWhereEachEpochStarted() {
        Cluster c = new Cluster(3, Cluster.Config.defaults());
        c.createTopic("t", 1, 3, 1, LogConfig.defaults().withSegmentBytes(60).compacted(0));
        List<Message> sameKey = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            sameKey.add(new Message("k", "v" + i, 0));
        }
        c.produce(1, TP, sameKey, Acks.ALL, -1, -1, 0);
        c.replicate(TP, 0);
        c.crashBroker(3, SEC);
        c.pauseReplication(2, true);
        c.produce(1, TP, List.of(new Message("ghost", "x", 0)), Acks.ONE, -1, -1, SEC); // offset 20, on broker 1 only
        c.crashBroker(1, SEC);
        c.produce(2, TP, sameKey, Acks.ALL, -1, -1, SEC); // a new epoch from offset 20
        assertTrue(c.maintain(2 * SEC) > 0);
        c.restartBroker(3, 3 * SEC);
        c.replicate(TP, 3 * SEC); // copies a log in which offset 20 is gone
        assertNull(c.log(3, TP).recordAt(20));
        c.crashBroker(2, 4 * SEC);
        c.restartBroker(1, 5 * SEC);
        c.replicate(TP, 5 * SEC);
        assertNull(c.log(1, TP).recordAt(20), "broker 1 drops the record that nobody else ever had");
        assertEquals(c.leaderLog(TP).logEndOffset(), c.log(1, TP).logEndOffset());
    }

    @Test
    void maintenanceAppliesRetentionAndCompactionBelowTheHighWatermarkOnly() {
        Cluster c = new Cluster(3, Cluster.Config.defaults());
        LogConfig small = LogConfig.defaults().withSegmentBytes(100);
        c.createTopic("old", 1, 3, 2, small.withRetention(10 * SEC, -1));
        c.createTopic("latest", 1, 3, 2, small.compacted(0));
        TopicPartition old = new TopicPartition("old", 0);
        TopicPartition latest = new TopicPartition("latest", 0);
        for (int i = 0; i < 20; i++) {
            List<Message> one = List.of(new Message("k", "v" + i, 0));
            c.produce(1, old, one, Acks.ONE, -1, -1, 0);
            c.produce(1, latest, one, Acks.ONE, -1, -1, 0);
            if (i == 9) {
                c.replicate(old, 0);
                c.replicate(latest, 0); // the other ten stay uncommitted
            }
        }
        assertTrue(c.maintain(60 * SEC) > 0);
        long start = c.leaderLog(old).logStartOffset();
        assertTrue(start > 0 && start <= 10, "deleted up to " + start + ", committed up to 10");
        assertEquals("v9", c.leaderLog(latest).recordAt(9).value(), "the last committed value of the key stays");
        assertTrue(c.leaderLog(latest).recordCount() < 20);
        c.crashBroker(1, 60 * SEC);
        assertEquals("v9", c.fetch(latest, 0, 10).get(0).value(), "the new leader still has it");
        assertEquals(0, c.offline());
    }
}
