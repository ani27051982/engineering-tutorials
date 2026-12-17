package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.outbox.relay.PartitionLeases;
import com.tutorials.outbox.store.Database;
import com.tutorials.outbox.support.VirtualClock;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Partition ownership: fair shares, failover after a crash, a join, no partition owned twice.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PartitionLeasesTest {

    private final VirtualClock clock = new VirtualClock(10_000);
    private final PartitionLeases leases = new PartitionLeases(new Database(clock), 16, 3_000, 3_000);

    @Test
    void relaysThatJoinFirstSplitThePartitionsFairly() {
        for (String r : List.of("r1", "r2", "r3")) {
            leases.join(r);
        }
        assertEquals(List.of(0, 1, 2, 3, 4, 5), leases.heartbeat("r1"));
        assertEquals(List.of(6, 7, 8, 9, 10, 11), leases.heartbeat("r2"));
        assertEquals(List.of(12, 13, 14, 15), leases.heartbeat("r3"));
        assertEquals(16, leases.ownerChanges());
    }

    @Test
    void aCrashedRelaysPartitionsMoveAfterItsLeaseExpires() {
        leases.join("r1");
        leases.join("r2");
        assertEquals(8, leases.heartbeat("r1").size());
        assertEquals(8, leases.heartbeat("r2").size());
        clock.advance(2_000);
        assertEquals(8, leases.heartbeat("r1").size(), "r2's lease is still valid");
        clock.advance(1_500);
        List<Integer> all = leases.heartbeat("r1");
        assertEquals(16, all.size(), "r2 missed its heartbeats: r1 owns everything");
        assertTrue(leases.leases().get(8).epoch() > 1, "the epoch counts the owner change");
    }

    @Test
    void aJoiningRelayGetsTheSurplusOthersShed() {
        leases.join("r1");
        assertEquals(16, leases.heartbeat("r1").size());
        leases.join("r2");
        assertEquals(0, leases.heartbeat("r2").size(), "nothing is free yet");
        assertEquals(8, leases.heartbeat("r1").size(), "r1 sheds down to its fair share");
        assertEquals(8, leases.heartbeat("r2").size());
        Set<Integer> union = new HashSet<>(leases.owned("r1"));
        union.addAll(leases.owned("r2"));
        assertEquals(16, union.size(), "every partition owned exactly once");
    }
}
