package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.eventsourcing.command.Command;
import com.tutorials.eventsourcing.command.CommandHandler;
import com.tutorials.eventsourcing.command.CommandResult;
import com.tutorials.eventsourcing.domain.AccountEvent;
import com.tutorials.eventsourcing.domain.DomainException;
import com.tutorials.eventsourcing.domain.MoneyDeposited;
import com.tutorials.eventsourcing.snapshot.AccountRepository;
import com.tutorials.eventsourcing.snapshot.SnapshotStore;
import com.tutorials.eventsourcing.store.ConcurrencyException;
import com.tutorials.eventsourcing.store.EventStore;
import com.tutorials.eventsourcing.store.InMemoryEventStore;
import com.tutorials.eventsourcing.store.StoredEvent;
import com.tutorials.eventsourcing.support.ManualClock;
import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Example 5, command side: load, decide, append, retry.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CommandHandlerTest {

    private final InMemoryEventStore store = new InMemoryEventStore(new ManualClock(Instant.EPOCH));
    private final AccountRepository repository = new AccountRepository(store, new SnapshotStore(), 0);
    private final CommandHandler handler = new CommandHandler(repository, 3);

    @Test
    void handlesTheThreeCommands() {
        assertEquals(1, handler.handle(new Command.OpenAccount("a", "Ada")).newVersion());
        assertEquals(2, handler.handle(new Command.Deposit("a", 500)).newVersion());
        CommandResult result = handler.handle(new Command.Withdraw("a", 200));
        assertEquals(3, result.newVersion());
        assertEquals(1, result.attempts());
        assertEquals(300, repository.load("a").balanceCents());
    }

    @Test
    void businessRuleViolationsAreRejectedAndNothingIsStored() {
        handler.handle(new Command.OpenAccount("a", "Ada"));
        assertEquals(DomainException.Reason.INSUFFICIENT_FUNDS,
                assertThrows(DomainException.class, () -> handler.handle(new Command.Withdraw("a", 1))).reason());
        assertEquals(DomainException.Reason.ALREADY_EXISTS,
                assertThrows(DomainException.class, () -> handler.handle(new Command.OpenAccount("a", "X"))).reason());
        assertEquals(DomainException.Reason.NOT_FOUND,
                assertThrows(DomainException.class, () -> handler.handle(new Command.Deposit("zz", 1))).reason());
        assertEquals(1, store.size());
    }

    @Test
    void staleClientVersionIsAConflictNotARetry() {
        handler.handle(new Command.OpenAccount("a", "Ada"));
        handler.handle(new Command.Deposit("a", 100));
        ConcurrencyException e = assertThrows(ConcurrencyException.class,
                () -> handler.handle(new Command.Deposit("a", 100, 1L)));
        assertEquals(2, e.actualVersion());
        assertEquals(3, handler.handle(new Command.Deposit("a", 100, 2L)).newVersion());
    }

    @Test
    void conflictWithoutClientVersionIsRetriedAgainstFreshState() {
        handler.handle(new Command.OpenAccount("a", "Ada"));
        // A store that lets one competing write in just before our first append.
        EventStore racing = new EventStore() {
            private boolean raced;

            @Override
            public List<StoredEvent> append(String streamId, long expectedVersion,
                                            List<? extends AccountEvent> events) {
                if (!raced) {
                    raced = true;
                    store.append(streamId, EventStore.ANY_VERSION, List.of(new MoneyDeposited(streamId, 1)));
                }
                return store.append(streamId, expectedVersion, events);
            }

            @Override
            public List<StoredEvent> readStream(String streamId, long afterVersion) {
                return store.readStream(streamId, afterVersion);
            }

            @Override
            public List<StoredEvent> readAll(long afterPosition) {
                return store.readAll(afterPosition);
            }

            @Override
            public long currentVersion(String streamId) {
                return store.currentVersion(streamId);
            }

            @Override
            public void subscribe(Consumer<StoredEvent> l) {
                store.subscribe(l);
            }
        };
        CommandHandler retrying = new CommandHandler(new AccountRepository(racing, new SnapshotStore(), 0), 3);
        CommandResult result = retrying.handle(new Command.Deposit("a", 100));
        assertEquals(2, result.attempts());
        assertEquals(3, result.newVersion());
        assertEquals(101, repository.load("a").balanceCents());
    }

    @Test
    void rejectsZeroAttempts() {
        assertThrows(IllegalArgumentException.class, () -> new CommandHandler(repository, 0));
    }
}
