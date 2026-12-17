package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.eventsourcing.domain.AccountOpened;
import com.tutorials.eventsourcing.domain.MoneyDeposited;
import com.tutorials.eventsourcing.store.ConcurrencyException;
import com.tutorials.eventsourcing.store.EventStore;
import com.tutorials.eventsourcing.store.InMemoryEventStore;
import com.tutorials.eventsourcing.store.StoredEvent;
import com.tutorials.eventsourcing.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Example 2: append-only event store with optimistic concurrency.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class InMemoryEventStoreTest {

    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    private final ManualClock clock = new ManualClock(T0);
    private final InMemoryEventStore store = new InMemoryEventStore(clock);

    @Test
    void appendAssignsStreamVersionsGlobalPositionsAndTimestamps() {
        store.append("a", EventStore.NO_STREAM, List.of(new AccountOpened("a", "Ada")));
        clock.advance(Duration.ofSeconds(5));
        List<StoredEvent> stored = store.append("b", EventStore.NO_STREAM,
                List.of(new AccountOpened("b", "Bob"), new MoneyDeposited("b", 10)));
        assertEquals(List.of(1L, 2L), stored.stream().map(StoredEvent::version).toList());
        assertEquals(List.of(2L, 3L), stored.stream().map(StoredEvent::globalPosition).toList());
        assertEquals(T0.plusSeconds(5), stored.get(0).recordedAt());
        assertEquals(2, store.currentVersion("b"));
        assertEquals(0, store.currentVersion("unknown"));
    }

    @Test
    void wrongExpectedVersionIsRejectedAndNothingIsWritten() {
        store.append("a", 0, List.of(new AccountOpened("a", "Ada")));
        ConcurrencyException e = assertThrows(ConcurrencyException.class,
                () -> store.append("a", 0, List.of(new MoneyDeposited("a", 1), new MoneyDeposited("a", 2))));
        assertEquals(0, e.expectedVersion());
        assertEquals(1, e.actualVersion());
        assertEquals("a", e.streamId());
        assertEquals(1, store.size());
    }

    @Test
    void anyVersionSkipsTheCheck() {
        store.append("a", 0, List.of(new AccountOpened("a", "Ada")));
        store.append("a", EventStore.ANY_VERSION, List.of(new MoneyDeposited("a", 1)));
        assertEquals(2, store.currentVersion("a"));
    }

    @Test
    void readStreamAfterVersionAndReadAllAfterPosition() {
        store.append("a", 0, List.of(new AccountOpened("a", "Ada"), new MoneyDeposited("a", 1)));
        store.append("b", 0, List.of(new AccountOpened("b", "Bob")));
        store.append("a", 2, List.of(new MoneyDeposited("a", 2)));
        assertEquals(List.of(3L), store.readStream("a", 2).stream().map(StoredEvent::version).toList());
        assertEquals(3, store.readStream("a").size());
        assertEquals(List.of("b", "a"), store.readAll(2).stream().map(StoredEvent::streamId).toList());
        assertTrue(store.readAll(99).isEmpty());
        assertTrue(store.readStream("zzz").isEmpty());
    }

    @Test
    void subscribersSeeEveryEventInOrderAndTheirFailuresDoNotFailTheAppend() {
        List<Long> seen = new ArrayList<>();
        store.subscribe(e -> seen.add(e.globalPosition()));
        store.subscribe(e -> {
            throw new IllegalStateException("broken read model");
        });
        store.append("a", 0, List.of(new AccountOpened("a", "Ada"), new MoneyDeposited("a", 1)));
        assertEquals(List.of(1L, 2L), seen);
        assertEquals(2, store.subscriberFailures());
    }

    @Test
    void rejectsEmptyAppendsAndEventsOfAnotherStream() {
        assertThrows(IllegalArgumentException.class, () -> store.append("a", 0, List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> store.append("a", 0, List.of(new AccountOpened("b", "Bob"))));
    }

    @Test
    void storedEventValidatesMetadata() {
        assertThrows(IllegalArgumentException.class,
                () -> new StoredEvent("a", 0, 1, T0, new AccountOpened("a", "Ada")));
    }
}
