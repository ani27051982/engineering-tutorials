package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.outbox.broker.Message;
import com.tutorials.outbox.broker.MessageBroker;
import com.tutorials.outbox.broker.PublishException;
import com.tutorials.outbox.consumer.InboxConsumer;
import com.tutorials.outbox.consumer.InboxConsumer.Outcome;
import com.tutorials.outbox.consumer.NaiveConsumer;
import com.tutorials.outbox.outbox.OutboxEvent;
import com.tutorials.outbox.support.VirtualClock;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The inbox consumer: duplicates, early messages, markers, handler failures, redelivery.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class InboxConsumerTest {

    private final VirtualClock clock = new VirtualClock(1_000);
    private final InboxConsumer consumer = new InboxConsumer("shipping", clock, 3);

    private static Message msg(String eventId, String aggregate, long seq, String type) {
        return new Message(eventId, aggregate, seq, type, "{}", 0, 0, "relay", 0, 0);
    }

    @Test
    void aDuplicateIsSkippedAndTheEffectStaysAppliedOnce() {
        assertEquals(Outcome.APPLIED, consumer.handle(msg("e1", "o-1", 1, "OrderCreated")));
        assertEquals(Outcome.DUPLICATE, consumer.handle(msg("e1", "o-1", 1, "OrderCreated")));
        assertEquals(1, consumer.applied());
        assertEquals(1, consumer.duplicatesSkipped());
        assertEquals(0, consumer.duplicateApplies());
        Object view = consumer.db().get(InboxConsumer.VIEW, "o-1");
        assertEquals(1L, ((Map<?, ?>) view).get("version"));
    }

    @Test
    void anEarlyMessageIsParkedUntilItsPredecessorArrives() {
        assertEquals(Outcome.PARKED, consumer.handle(msg("e3", "o-1", 3, "OrderShipped")));
        assertEquals(Outcome.PARKED, consumer.handle(msg("e2", "o-1", 2, "OrderPaid")));
        assertEquals(2, consumer.parkedNow());
        assertEquals(Outcome.APPLIED, consumer.handle(msg("e1", "o-1", 1, "OrderCreated")));
        assertEquals(0, consumer.parkedNow());
        assertEquals(3, consumer.applied());
        assertEquals(0, consumer.outOfOrderApplies());
        List<Long> seqs = consumer.appliedLog().stream().map(InboxConsumer.Applied::seq).toList();
        assertEquals(List.of(1L, 2L, 3L), seqs);
    }

    @Test
    void afterInboxCleanupTheSequenceStillCatchesLateDuplicates() {
        consumer.handle(msg("e1", "o-1", 1, "OrderCreated"));
        clock.advance(10_000);
        assertEquals(1, consumer.cleanupInbox(clock.millis(), 5_000));
        assertEquals(Outcome.DUPLICATE, consumer.handle(msg("e1", "o-1", 1, "OrderCreated")));
        assertEquals(1, consumer.applied());
    }

    @Test
    void aDeadLetterMarkerAdvancesTheSequenceWithoutAnEffect() {
        assertEquals(Outcome.APPLIED, consumer.handle(msg("e1", "o-1", 1, OutboxEvent.DEAD_LETTERED)));
        assertEquals(Outcome.APPLIED, consumer.handle(msg("e2", "o-1", 2, "OrderPaid")));
        assertEquals(1, consumer.applied());
        assertEquals(1, consumer.markers());
    }

    @Test
    void aMessageTheHandlerKeepsRefusingGoesToTheConsumerDlq() {
        InboxConsumer picky = new InboxConsumer("picky", clock, 3, (tx, m) -> {
            if (m.eventId().equals("bad")) {
                throw new IllegalArgumentException("unparseable");
            }
        });
        Message bad = msg("bad", "o-1", 1, "OrderCreated");
        assertEquals(Outcome.FAILED, picky.handle(bad));
        assertEquals(Outcome.FAILED, picky.handle(bad));
        assertEquals(Outcome.DEAD_LETTERED, picky.handle(bad));
        assertEquals(Outcome.APPLIED, picky.handle(msg("ok", "o-1", 2, "OrderPaid")), "o-1 is not blocked");
        assertEquals(1, picky.deadLettered());
        assertEquals(1, picky.db().count(InboxConsumer.DLQ, "", "\uffff"));
    }

    @Test
    void redeliveredBatchesAndShuffledDeliveryStillApplyOnceInOrder() throws PublishException {
        MessageBroker broker = new MessageBroker(clock, 1);
        for (int i = 1; i <= 5; i++) {
            for (int seq = 1; seq <= 4; seq++) {
                broker.publish(Message.of("e-" + i + "-" + seq, "o-" + i, seq, "E", "{}", 0, "r"));
            }
        }
        consumer.reorderDeliveries(5, 3);
        consumer.redeliverEvery(1); // every batch is "crashed" before its offset commit
        consumer.drain(broker, 3);
        assertEquals(20, consumer.applied());
        assertEquals(0, consumer.duplicateApplies());
        assertEquals(0, consumer.outOfOrderApplies());
        assertEquals(40, consumer.duplicatesSkipped(), "two replays of 20 messages");
        NaiveConsumer naive = new NaiveConsumer();
        for (int r = 0; r < 2; r++) {
            for (Message m : broker.fetch(0, 0, 100)) {
                naive.handle(m);
            }
        }
        assertEquals(20, naive.duplicateApplies(), "the naive consumer applies a replay again");
    }

    @Test
    void replayingADeadLetteredEventIsSkippedButANewEventRepairsIt() {
        consumer.handle(msg("e1", "o-1", 1, OutboxEvent.DEAD_LETTERED));
        assertEquals(Outcome.DUPLICATE, consumer.handle(msg("e1", "o-1", 1, "OrderCreated")));
        assertEquals(Outcome.DUPLICATE, consumer.handle(msg("e1-fixed", "o-1", 1, "OrderCreated")),
                "a new event id does not help: sequence 1 is done");
        assertEquals(0, consumer.applied());
        assertEquals(Outcome.APPLIED, consumer.handle(msg("e2", "o-1", 2, "OrderCreated")));
        assertEquals(1, consumer.applied());
    }
}
