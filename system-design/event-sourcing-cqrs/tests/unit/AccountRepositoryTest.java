package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.eventsourcing.domain.BankAccount;
import com.tutorials.eventsourcing.snapshot.AccountRepository;
import com.tutorials.eventsourcing.snapshot.Snapshot;
import com.tutorials.eventsourcing.snapshot.SnapshotStore;
import com.tutorials.eventsourcing.store.ConcurrencyException;
import com.tutorials.eventsourcing.store.InMemoryEventStore;
import com.tutorials.eventsourcing.support.ManualClock;
import java.time.Instant;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Example 3 (replay) and example 4 (snapshots every N events).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class AccountRepositoryTest {

    private final InMemoryEventStore store = new InMemoryEventStore(new ManualClock(Instant.EPOCH));
    private final SnapshotStore snapshots = new SnapshotStore();

    private static void deposit(AccountRepository repo, String id, long cents) {
        BankAccount account = repo.load(id);
        repo.save(account, account.deposit(cents));
    }

    private static void open(AccountRepository repo, String id) {
        BankAccount account = repo.load(id);
        repo.save(account, account.open("Ada"));
    }

    @Test
    void loadOfUnknownAccountIsEmpty() {
        AccountRepository repo = new AccountRepository(store, snapshots, 0);
        BankAccount account = repo.load("ghost");
        assertFalse(account.isOpen());
        assertEquals(0, account.version());
    }

    @Test
    void withoutSnapshotsLoadReplaysTheWholeStream() {
        AccountRepository repo = new AccountRepository(store, snapshots, 0);
        open(repo, "a");
        for (int i = 0; i < 9; i++) {
            deposit(repo, "a", 100);
        }
        BankAccount account = repo.load("a");
        assertEquals(900, account.balanceCents());
        assertEquals(10, repo.lastReplayedEvents());
        assertEquals(0, snapshots.saves());
    }

    @Test
    void snapshotEveryFiveEventsBoundsTheReplay() {
        AccountRepository repo = new AccountRepository(store, snapshots, 5);
        open(repo, "a");
        for (int i = 0; i < 11; i++) {
            deposit(repo, "a", 100); // versions 2..12 -> snapshots at 5 and 10
        }
        assertEquals(2, snapshots.saves());
        assertEquals(new Snapshot("a", 10, "Ada", 900), snapshots.latest("a").orElseThrow());
        BankAccount account = repo.load("a");
        assertEquals(1_100, account.balanceCents());
        assertEquals(12, account.version());
        assertEquals(2, repo.lastReplayedEvents()); // only versions 11 and 12
    }

    @Test
    void saveAppliesEventsToTheAccountAndUsesItsVersionAsExpectedVersion() {
        AccountRepository repo = new AccountRepository(store, snapshots, 0);
        open(repo, "a");
        BankAccount first = repo.load("a");
        BankAccount second = repo.load("a");
        repo.save(first, first.deposit(10));
        assertEquals(2, first.version());
        assertThrows(ConcurrencyException.class, () -> repo.save(second, second.deposit(20)));
    }

    @Test
    void olderSnapshotNeverReplacesNewerOne() {
        snapshots.save(new Snapshot("a", 10, "Ada", 1));
        snapshots.save(new Snapshot("a", 5, "Ada", 2));
        assertEquals(10, snapshots.latest("a").orElseThrow().version());
        assertTrue(snapshots.latest("b").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> new AccountRepository(store, snapshots, -1));
    }
}
