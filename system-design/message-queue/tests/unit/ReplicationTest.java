package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.messagequeue.replication.Acks;
import com.tutorials.messagequeue.replication.KeyValue;
import com.tutorials.messagequeue.replication.LogEntry;
import com.tutorials.messagequeue.replication.PartitionUnavailableException;
import com.tutorials.messagequeue.replication.ProduceError;
import com.tutorials.messagequeue.replication.ProduceResult;
import com.tutorials.messagequeue.replication.ReplicatedPartition;
import com.tutorials.messagequeue.replication.ReplicationCluster;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Partition replication: leader and followers, ISR, high watermark, acks and
 * min.insync.replicas, clean and unclean leader election.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ReplicationTest {

    private final AtomicLong now = new AtomicLong(0);
    private final ReplicationCluster cluster = new ReplicationCluster(3, now::get);

    private ReplicatedPartition topic(int minIsr, boolean unclean) {
        return cluster.createTopic("t", 1, 3, minIsr, unclean, 100).getFirst();
    }

    private static ProduceResult append(ReplicatedPartition p, Acks acks, String v) {
        return p.append(ReplicatedPartition.ANY_BROKER, acks, -1, (short) 0, 0, List.of(new KeyValue(null, v)), 0);
    }

    private static List<String> values(List<LogEntry> entries) {
        return entries.stream().map(LogEntry::value).toList();
    }

    @Test
    void placementSpreadsLeadersOverBrokers() {
        List<ReplicatedPartition> ps = cluster.createTopic("orders", 6, 3, 2, false, 100);
        assertEquals(List.of(0, 1, 2), ps.get(0).replicas());
        assertEquals(List.of(1, 2, 0), ps.get(1).replicas());
        assertEquals(Map.of(0, 2, 1, 2, 2, 2), cluster.leadersPerBroker());
        assertThrows(IllegalArgumentException.class, () -> cluster.createTopic("x", 1, 4, 1, false, 100));
        assertThrows(IllegalArgumentException.class, () -> cluster.createTopic("y", 1, 3, 4, false, 100));
        assertThrows(IllegalStateException.class, () -> cluster.createTopic("orders", 1, 3, 2, false, 100));
    }

    @Test
    void highWatermarkMovesOnlyWhenEveryIsrMemberReportedTheRecord() {
        ReplicatedPartition p = topic(2, false);
        append(p, Acks.LEADER, "a");
        assertEquals(1, p.logEndOffset());
        assertEquals(0, p.highWatermark(), "only the leader has it");
        p.followerFetch(1, 0, 100);
        p.followerFetch(2, 0, 100);
        assertEquals(1, p.log(1).logEndOffset(), "copied ...");
        assertEquals(0, p.highWatermark(), "... but the leader learns that on the next fetch");
        p.followerFetch(1, 0, 100);
        assertEquals(0, p.highWatermark(), "broker 2 has not reported yet");
        p.followerFetch(2, 0, 100);
        assertEquals(1, p.highWatermark());
    }

    @Test
    void consumersSeeOnlyCommittedRecordsSoReadYourWritesNeedsAcksAll() {
        ReplicatedPartition p = topic(2, false);
        ProduceResult r = append(p, Acks.LEADER, "a");
        assertTrue(r.ok());
        // acks=1 answered, yet a consumer cannot read it: it is not committed.
        assertEquals(List.of(), p.consumerFetch(0, 10));
        ProduceResult all = cluster.produce("t", null, "b", Acks.ALL, -1, (short) 0, 0);
        assertTrue(all.ok());
        assertEquals(List.of("a", "b"), values(p.consumerFetch(0, 10)), "acks=all answered after the HW passed it");
    }

    @Test
    void acksAllIsRefusedWhenTheIsrIsSmallerThanMinInsyncReplicas() {
        ReplicatedPartition p = topic(2, false);
        cluster.crash(1);
        assertTrue(cluster.produce("t", null, "a", Acks.ALL, -1, (short) 0, 0).ok(), "ISR {0,2} is still 2");
        cluster.crash(2);
        ProduceResult r = cluster.produce("t", null, "b", Acks.ALL, -1, (short) 0, 0);
        assertEquals(ProduceError.NOT_ENOUGH_REPLICAS, r.error());
        assertEquals(1, p.logEndOffset(), "refused before appending");
        assertTrue(cluster.produce("t", null, "c", Acks.LEADER, -1, (short) 0, 0).ok(),
                "acks=1 does not look at the ISR at all");
        assertEquals(1, cluster.underReplicatedPartitions());
    }

    @Test
    void slowFollowerLeavesTheIsrAfterTheLagTimeAndTheHighWatermarkMovesOn() {
        ReplicatedPartition p = topic(2, false);
        append(p, Acks.ALL, "a");
        p.followerFetch(1, 10, 100);
        p.followerFetch(1, 20, 100); // broker 2 is paused (GC) and never fetches
        assertEquals(0, p.highWatermark(), "acks=all would still be waiting on broker 2");
        assertEquals(0, p.maybeShrinkIsr(100), "100 ms is the limit, not yet over it");
        assertEquals(1, p.maybeShrinkIsr(101));
        assertEquals(List.of(0, 1), p.isr());
        assertEquals(1, p.highWatermark(), "committed without the slow follower");
        assertTrue(p.underReplicated());
        p.followerFetch(2, 150, 100);
        p.followerFetch(2, 151, 100);
        assertEquals(List.of(0, 1, 2), p.isr(), "caught up again, back in the ISR");
        assertEquals(1, p.isrShrinks());
        assertEquals(1, p.isrExpands());
    }

    @Test
    void healthyFollowerUnderSteadyLoadStaysInTheIsr() {
        ReplicatedPartition p = topic(2, false);
        // A new record arrives before every fetch, so the follower is never fully caught up
        // at the moment it fetches; it reaches the previous fetch's end offset each time.
        for (int t = 0; t < 1_000; t += 10) {
            append(p, Acks.ALL, "r" + t);
            p.followerFetch(1, t, 100);
            p.followerFetch(2, t, 100);
            p.maybeShrinkIsr(t);
        }
        assertEquals(List.of(0, 1, 2), p.isr());
    }

    @Test
    void cleanFailoverKeepsEveryCommittedRecord() {
        ReplicatedPartition p = topic(2, false);
        for (String v : List.of("a", "b", "c")) {
            assertTrue(cluster.produce("t", null, v, Acks.ALL, -1, (short) 0, 0).ok());
        }
        cluster.crash(0);
        assertEquals(1, p.leader());
        assertEquals(1, p.leaderEpoch());
        assertEquals(List.of(1, 2), p.isr());
        cluster.replicate();
        assertEquals(List.of("a", "b", "c"), values(p.consumerFetch(0, 10)));
    }

    @Test
    void acksOneLosesAnAcknowledgedRecordWhenTheLeaderDiesBeforeReplicating() {
        ReplicatedPartition p = topic(2, false);
        cluster.produce("t", null, "a", Acks.ALL, -1, (short) 0, 0);
        assertTrue(cluster.produce("t", null, "b", Acks.LEADER, -1, (short) 0, 0).ok(), "acknowledged");
        cluster.crash(0);
        cluster.produce("t", null, "c", Acks.ALL, -1, (short) 0, 0);
        cluster.restart(0, false);
        cluster.replicate();
        assertEquals(List.of("a", "c"), p.log(0).values(), "the old leader truncated b away");
        assertEquals(List.of("a", "c"), p.log(1).values());
    }

    @Test
    void uncleanElectionLosesCommittedRecordsCleanElectionWaits() {
        for (boolean unclean : new boolean[] {false, true}) {
            ReplicationCluster c = new ReplicationCluster(3, now::get);
            ReplicatedPartition p = c.createTopic("t", 1, 3, 1, unclean, 100).getFirst();
            c.produce("t", null, "a", Acks.ALL, -1, (short) 0, 0);
            c.crash(1);
            c.crash(2);
            assertTrue(c.produce("t", null, "b", Acks.ALL, -1, (short) 0, 0).ok(), "min.insync=1 accepts");
            c.restart(1, false); // out of sync: it has only "a"
            c.crash(0);
            if (!unclean) {
                assertTrue(p.offline());
                assertThrows(PartitionUnavailableException.class, () -> p.consumerFetch(0, 1));
                assertEquals(ProduceError.LEADER_NOT_AVAILABLE,
                        c.produce("t", null, "x", Acks.ALL, -1, (short) 0, 0).error());
                c.restart(0, false);
                assertEquals(0, p.leader(), "the last in-sync replica leads again");
                assertEquals(List.of("a", "b"), values(p.consumerFetch(0, 10)), "nothing lost, only unavailable");
            } else {
                assertEquals(1, p.leader(), "out-of-sync broker 1 elected");
                assertEquals(1, p.uncleanElections());
                c.produce("t", null, "c", Acks.ALL, -1, (short) 0, 0);
                c.restart(0, false);
                c.replicate();
                assertEquals(List.of("a", "c"), p.log(0).values(), "acknowledged, committed b is gone");
            }
        }
    }

    @Test
    void requestToTheOldLeaderIsFenced() {
        ReplicatedPartition p = topic(1, false);
        cluster.crash(0);
        cluster.restart(0, false);
        ProduceResult r = p.append(0, Acks.LEADER, -1, (short) 0, 0, List.of(new KeyValue(null, "x")), 0);
        assertEquals(ProduceError.NOT_LEADER_OR_FOLLOWER, r.error());
        assertTrue(r.error().retriable());
        assertTrue(p.append(1, Acks.LEADER, -1, (short) 0, 0, List.of(new KeyValue(null, "x")), 0).ok());
    }

    @Test
    void preferredLeaderElectionRebalancesLeadershipAfterARestart() {
        cluster.createTopic("orders", 6, 3, 2, false, 100);
        cluster.crash(1);
        assertEquals(0, cluster.leadersPerBroker().get(1));
        cluster.restart(1, true);
        cluster.replicate();
        cluster.replicate();
        assertEquals(2, cluster.electPreferredLeaders(), "two partitions move back to broker 1");
        assertEquals(Map.of(0, 2, 1, 2, 2, 2), cluster.leadersPerBroker());
        assertFalse(cluster.partition("orders", 1).underReplicated());
    }
}
