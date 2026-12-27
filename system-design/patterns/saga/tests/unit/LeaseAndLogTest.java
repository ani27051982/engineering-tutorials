package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.saga.core.SagaState;
import com.tutorials.saga.orchestration.FencedException;
import com.tutorials.saga.orchestration.LeaseTable;
import com.tutorials.saga.orchestration.SagaLog;
import com.tutorials.saga.orchestration.SagaRecord;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Leases with fencing tokens, and the saga log that checks them.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LeaseAndLogTest {

    @Test
    void aLeaseIsExclusiveUntilItExpiresAndEveryNewHolderGetsAHigherToken() {
        LeaseTable t = new LeaseTable(4);
        LeaseTable.Lease a = t.tryAcquire(0, "orch-1/1", 0, 2_000);
        assertEquals(1, a.token());
        assertNull(t.tryAcquire(0, "orch-2/1", 1_000, 2_000));
        assertNotNull(t.renew(0, "orch-1/1", 1, 1_500, 2_000));
        assertNull(t.tryAcquire(0, "orch-2/1", 3_000, 2_000));
        LeaseTable.Lease b = t.tryAcquire(0, "orch-2/1", 3_500, 2_000);
        assertEquals(2, b.token());
        assertNull(t.renew(0, "orch-1/1", 1, 3_600, 2_000), "the old holder cannot renew after losing it");
        assertEquals("orch-2/1", t.current(0, 3_600).owner());
    }

    @Test
    void aRestartedInstanceIsANewSessionAndGetsANewToken() {
        LeaseTable t = new LeaseTable(1);
        t.tryAcquire(0, "orch-1/1", 0, 2_000);
        assertNull(t.tryAcquire(0, "orch-1/2", 500, 2_000));
        assertEquals(2, t.tryAcquire(0, "orch-1/2", 2_500, 2_000).token());
    }

    @Test
    void membersAreLiveWhileTheyHeartbeat() {
        LeaseTable t = new LeaseTable(1);
        t.heartbeat("orch-1", "orch-1/1", 0, 2_000);
        t.heartbeat("orch-2", "orch-2/1", 0, 2_000);
        t.heartbeat("orch-1", "orch-1/1", 1_500, 2_000);
        assertEquals(List.of("orch-1"), t.liveMembers(2_500));
    }

    private static SagaRecord row(String id, int partition, SagaState state) {
        SagaRecord r = new SagaRecord();
        r.sagaId = id;
        r.partition = partition;
        r.state = state;
        return r;
    }

    @Test
    void theLogRefusesAWriteWithAnOlderTokenThanItHasSeen() {
        SagaLog log = new SagaLog(2, true);
        log.insert(row("s1", 0, SagaState.NEW));
        log.write(row("s1", 0, SagaState.RESERVING), 1);
        log.write(row("s1", 0, SagaState.CHARGING), 2);
        FencedException e = assertThrows(FencedException.class,
                () -> log.write(row("s1", 0, SagaState.COMPENSATING), 1));
        assertTrue(e.getMessage().contains("partition 0 is at token 2"), e.getMessage());
        assertEquals(SagaState.CHARGING, log.get("s1").state);
        assertEquals(1, log.fencedWrites());
        log.write(row("s2", 1, SagaState.RESERVING), 1);
        assertEquals(2, log.highestToken(0));
        assertEquals(1, log.highestToken(1));
    }

    @Test
    void takingAPartitionFencesTheOldOwnerBeforeTheNewOneWritesAnything() {
        SagaLog log = new SagaLog(2, true);
        log.insert(row("s1", 0, SagaState.NEW));
        log.write(row("s1", 0, SagaState.RESERVING), 1);
        log.fence(0, 2);
        assertThrows(FencedException.class, () -> log.write(row("s1", 0, SagaState.COMPENSATING), 1));
        assertEquals(SagaState.RESERVING, log.get("s1").state);
        log.write(row("s1", 0, SagaState.CHARGING), 2);
        log.fence(0, 1);
        assertEquals(2, log.highestToken(0), "a token never goes back");
        assertEquals(0, log.highestToken(1), "other partitions are not touched");
    }

    @Test
    void withoutFencingTheStaleWriteWins() {
        SagaLog log = new SagaLog(1, false);
        log.insert(row("s1", 0, SagaState.NEW));
        log.write(row("s1", 0, SagaState.CHARGING), 2);
        log.write(row("s1", 0, SagaState.COMPENSATING), 1);
        assertEquals(SagaState.COMPENSATING, log.get("s1").state);
    }

    @Test
    void openSagasArePerPartitionAndLeaveWhenTheyEnd() {
        SagaLog log = new SagaLog(2, true);
        assertTrue(log.insert(row("s1", 0, SagaState.NEW)));
        assertEquals(false, log.insert(row("s1", 0, SagaState.NEW)));
        log.insert(row("s2", 1, SagaState.NEW));
        assertEquals(1, log.open(0).size());
        log.write(row("s1", 0, SagaState.COMPLETED), 1);
        assertEquals(0, log.open(0).size());
        assertEquals(1, log.openCount());
    }
}
