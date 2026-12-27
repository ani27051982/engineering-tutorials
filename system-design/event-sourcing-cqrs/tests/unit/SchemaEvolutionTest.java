package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.eventsourcing.domain.AccountEvent;
import com.tutorials.eventsourcing.domain.AccountOpened;
import com.tutorials.eventsourcing.domain.BankAccount;
import com.tutorials.eventsourcing.domain.MoneyDeposited;
import com.tutorials.eventsourcing.domain.MoneyWithdrawn;
import com.tutorials.eventsourcing.domain.TransferCreditCancelled;
import com.tutorials.eventsourcing.domain.TransferCredited;
import com.tutorials.eventsourcing.domain.TransferDebited;
import com.tutorials.eventsourcing.domain.TransferRefunded;
import com.tutorials.eventsourcing.serialization.EventSerializer;
import com.tutorials.eventsourcing.serialization.SerializedEvent;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Event schema evolution: versioned stored events read through a chain of upcasters.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SchemaEvolutionTest {

    private final EventSerializer serializer = EventSerializer.standard();

    @Test
    void anOldStreamOfEveryVersionReplaysToTheRightBalance() {
        List<SerializedEvent> stored = List.of(
                new SerializedEvent("AccountOpened", 1, "{\"id\":\"old\",\"name\":\"Ada\"}"),
                new SerializedEvent("MoneyDeposited", 1, "{\"account\":\"old\",\"amount\":\"12.50\"}"),
                new SerializedEvent("MoneyDeposited", 2, "{\"account\":\"old\",\"amountCents\":1000}"),
                new SerializedEvent("MoneyWithdrawn", 1, "{\"accountId\":\"old\",\"amountCents\":250}"),
                new SerializedEvent("MoneyDeposited", 3, "{\"accountId\":\"old\",\"amountCents\":1}"));
        List<AccountEvent> events = stored.stream().map(serializer::deserialize).toList();
        assertEquals(new AccountOpened("old", "Ada"), events.get(0));
        assertEquals(new MoneyDeposited("old", 1_250), events.get(1), "v1 -> v2 -> v3");
        BankAccount account = BankAccount.replay("old", events);
        assertEquals(2_001, account.balanceCents());
        assertEquals(4, serializer.upcastsApplied(), "v1 open: 1 step, v1 deposit: 2, v2 deposit: 1");
    }

    @Test
    void currentEventsRoundTripWithoutUpcasting() {
        List<AccountEvent> events = List.of(new AccountOpened("a", "Ada \"the\" first"), new MoneyDeposited("a", 5),
                new MoneyWithdrawn("a", 3), new TransferDebited("a", "t1", "b", 2),
                new TransferCredited("a", "t2", "b", 9), new TransferCreditCancelled("b", "t1", "gave up"),
                new TransferRefunded("a", "t1", 2));
        assertEquals(EventSerializer.currentVersions().keySet(),
                events.stream().map(AccountEvent::type).collect(Collectors.toSet()), "every event type is covered");
        for (AccountEvent e : events) {
            SerializedEvent s = serializer.serialize(e);
            assertEquals(EventSerializer.currentVersions().get(e.type()), s.schemaVersion());
            assertEquals(e, serializer.deserialize(s));
        }
        assertEquals(0, serializer.upcastsApplied());
    }

    @Test
    void aVersionFromTheFutureFailsLoudly() {
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> serializer.deserialize(
                new SerializedEvent("MoneyDeposited", 4, "{\"accountId\":\"a\",\"amountCents\":1}")));
        assertTrue(e.getMessage().contains("newer code"));
        assertThrows(IllegalStateException.class,
                () -> serializer.deserialize(new SerializedEvent("AccountClosed", 1, "{}")));
    }

    @Test
    void aMissingUpcasterOrFieldIsAnError() {
        EventSerializer withoutUpcasters = new EventSerializer(List.of());
        assertThrows(IllegalStateException.class, () -> withoutUpcasters.deserialize(
                new SerializedEvent("AccountOpened", 1, "{\"id\":\"a\",\"name\":\"Ada\"}")));
        assertThrows(IllegalStateException.class, () -> serializer.deserialize(
                new SerializedEvent("AccountOpened", 1, "{\"id\":\"a\"}")));
    }

    @Test
    void eurosAreConvertedExactly() {
        assertEquals(29, EventSerializer.eurosToCents("0.29"));
        assertEquals(1_999, EventSerializer.eurosToCents("19.99"));
        assertEquals(500, EventSerializer.eurosToCents("5"));
        assertThrows(ArithmeticException.class, () -> EventSerializer.eurosToCents("0.125"));
    }
}
