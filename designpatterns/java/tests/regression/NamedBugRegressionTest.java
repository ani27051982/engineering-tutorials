package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import behavioral.command.Command;
import behavioral.command.CommandHistory;
import behavioral.observer.EventBus;
import behavioral.observer.Subscriber;
import creational.prototype.Document;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import microservices.apigateway.Router;
import microservices.circuitbreaker.CircuitBreaker;
import microservices.circuitbreaker.CircuitOpenException;
import microservices.outbox.OrderRecord;
import microservices.outbox.OrderStore;
import microservices.outbox.StoreWriteException;
import microservices.retry.RetryConfig;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Bugs that are easy to reintroduce. Each test name says which bug it guards
 * against.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class NamedBugRegressionTest {

    @Test
    void routerPrefixMustNotMatchInsideAPathSegment() {
        // Bug: path.startsWith(prefix) sent "/usersx" and "/users-admin" to the users service.
        Router router = new Router().addRoute("/users", "users");
        assertEquals(Optional.empty(), router.resolve("/usersx"));
        assertEquals(Optional.empty(), router.resolve("/users-admin"));
    }

    @Test
    void retryDelayDoesNotOverflowForLargeAttemptNumbers() {
        // Bug: base * (long) Math.pow(multiplier, i) overflows to a negative delay (or Long.MAX_VALUE
        // truncation), then min(negative, cap) sleeps a negative time.
        RetryConfig cfg = new RetryConfig(1000, 100, 10, 30_000);
        assertEquals(30_000, cfg.delayFor(62));
        assertEquals(30_000, cfg.delayFor(Integer.MAX_VALUE));
        RetryConfig huge = new RetryConfig(10, 1, Long.MAX_VALUE, Long.MAX_VALUE);
        assertEquals(Long.MAX_VALUE, huge.delayFor(2));
    }

    @Test
    void eventBusSubscriberUnsubscribingItselfDuringPublishDoesNotSkipTheNextOne() {
        // Bug: removing from an ArrayList while iterating it either throws
        // ConcurrentModificationException or silently skips the following subscriber.
        EventBus<String> bus = new EventBus<>();
        List<String> got = new ArrayList<>();
        AtomicReference<Subscriber<String>> once = new AtomicReference<>();
        once.set((topic, msg) -> {
            got.add("once:" + msg);
            bus.unsubscribe(once.get(), topic);
        });
        bus.subscribe(once.get(), "t");
        bus.subscribe((topic, msg) -> got.add("always:" + msg), "t");
        bus.publish("t", "m1");
        bus.publish("t", "m2");
        assertEquals(List.of("once:m1", "always:m1", "always:m2"), got);
    }

    @Test
    void halfOpenFailureRestartsTheResetTimerInsteadOfKeepingTheOldOne() {
        // Bug: forgetting to update opened_at on a failed trial lets the very next call through again.
        AtomicLong now = new AtomicLong();
        CircuitBreaker cb = new CircuitBreaker(1, 100, now::get);
        assertThrows(IllegalStateException.class, () -> cb.call(() -> {
            throw new IllegalStateException("down");
        }));
        now.set(100);
        assertThrows(IllegalStateException.class, () -> cb.call(() -> {
            throw new IllegalStateException("still down");
        }));
        now.set(101);
        assertThrows(CircuitOpenException.class, () -> cb.call(() -> "should not run"));
    }

    @Test
    void failedCommandIsNotRecordedInUndoHistory() {
        // Bug: pushing to the undo stack before execute() meant undo "reverted" a change that never happened.
        CommandHistory history = new CommandHistory();
        List<String> log = new ArrayList<>();
        Command failing = new Command() {
            @Override
            public void execute() {
                throw new IllegalStateException("rejected");
            }

            @Override
            public void undo() {
                log.add("undo ran");
            }
        };
        assertThrows(IllegalStateException.class, () -> history.execute(failing));
        assertFalse(history.canUndo());
        assertFalse(history.undo());
        assertTrue(log.isEmpty());
    }

    @Test
    void prototypeCopyMustNotShareNestedParagraphLists() {
        // Bug: copying the section list but not each Section shared the paragraph lists.
        Document original = new Document("t").addSection("s", "p1");
        Document copy = original.deepCopy();
        copy.sections().get(0).paragraphs().add("p2");
        assertEquals(List.of("p1"), original.sections().get(0).paragraphs());
    }

    @Test
    void outboxRollbackRemovesTheOrderWhenTheEventWriteFails() {
        // Bug: writing the order, then failing on the outbox append, left an order with no event:
        // downstream services never heard about it.
        OrderStore store = new OrderStore();
        store.failNextOutboxWrite();
        assertThrows(StoreWriteException.class, () -> store.saveOrder(new OrderRecord("o1", "ann", 1)));
        assertTrue(store.findOrder("o1").isEmpty());
        assertEquals(0, store.outboxSize());
    }
}
