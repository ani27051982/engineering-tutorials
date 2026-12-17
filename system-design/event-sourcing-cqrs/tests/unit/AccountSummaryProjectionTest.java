package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.eventsourcing.domain.AccountOpened;
import com.tutorials.eventsourcing.domain.MoneyDeposited;
import com.tutorials.eventsourcing.domain.MoneyWithdrawn;
import com.tutorials.eventsourcing.projection.AccountSummary;
import com.tutorials.eventsourcing.projection.AccountSummaryProjection;
import com.tutorials.eventsourcing.store.InMemoryEventStore;
import com.tutorials.eventsourcing.store.StoredEvent;
import com.tutorials.eventsourcing.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Example 5, query side: the read-model projection on its own (no
 * subscription).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class AccountSummaryProjectionTest {

    private static final Instant T0 = Instant.parse("2026-03-01T09:00:00Z");

    private final InMemoryEventStore store = new InMemoryEventStore(new ManualClock(T0, Duration.ofMinutes(1)));
    private final AccountSummaryProjection projection = new AccountSummaryProjection(store);

    private List<StoredEvent> seed() {
        store.append("a", 0, List.of(new AccountOpened("a", "Ada"), new MoneyDeposited("a", 1_000)));
        store.append("b", 0, List.of(new AccountOpened("b", "Bob"), new MoneyDeposited("b", 5_000)));
        store.append("a", 2, List.of(new MoneyWithdrawn("a", 400)));
        return store.readAll(0);
    }

    @Test
    void buildsOneSummaryPerAccount() {
        seed().forEach(projection);
        assertEquals(new AccountSummary("a", "Ada", 600, 2, 3, T0.plusSeconds(120)), projection.find("a").orElseThrow());
        assertEquals(List.of("a", "b"), projection.all().stream().map(AccountSummary::accountId).toList());
        assertEquals(List.of("b", "a"), projection.topByBalance(5).stream().map(AccountSummary::accountId).toList());
        assertEquals(6_000, projection.totalDepositedCents());
        assertEquals(400, projection.totalWithdrawnCents());
        assertEquals(5, projection.lastPosition());
    }

    @Test
    void duplicateDeliveriesAreIgnored() {
        List<StoredEvent> events = seed();
        events.forEach(projection);
        events.forEach(projection);
        assertEquals(600, projection.find("a").orElseThrow().balanceCents());
    }

    @Test
    void aGapTriggersACatchUpFromTheStore() {
        List<StoredEvent> events = seed();
        projection.accept(events.get(4)); // positions 1..4 were never delivered
        assertEquals(5, projection.lastPosition());
        assertEquals(600, projection.find("a").orElseThrow().balanceCents());
        assertEquals(5_000, projection.find("b").orElseThrow().balanceCents());
    }

    @Test
    void rebuildFromScratchGivesTheSameReadModel() {
        seed().forEach(projection);
        List<AccountSummary> before = projection.all();
        projection.rebuild();
        assertEquals(before, projection.all());
        assertTrue(projection.find("zzz").isEmpty());
    }
}
