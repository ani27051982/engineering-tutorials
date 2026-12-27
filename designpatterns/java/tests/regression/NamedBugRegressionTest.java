package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import behavioral.command.AppendCommand;
import behavioral.command.Command;
import behavioral.command.CommandHistory;
import behavioral.command.TextEditor;
import behavioral.observer.EventBus;
import behavioral.observer.Subscriber;
import creational.prototype.Document;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import microservices.apigateway.ApiGateway;
import microservices.apigateway.GatewayRequest;
import microservices.apigateway.GatewayResponse;
import microservices.apigateway.Router;
import microservices.circuitbreaker.CircuitBreaker;
import microservices.circuitbreaker.CircuitOpenException;
import microservices.circuitbreaker.CircuitState;
import microservices.outbox.OrderRecord;
import microservices.outbox.OrderStore;
import microservices.outbox.StoreWriteException;
import microservices.retry.RetryConfig;
import microservices.saga.SagaOrchestrator;
import microservices.saga.SagaResult;
import microservices.saga.SagaStatus;
import microservices.saga.SagaStep;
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
    void failedUndoOrRedoKeepsTheCommandInTheHistory() {
        // Bug: the command was popped before undo() ran, so when undo() threw it was gone and the
        // next undo() reverted an older command on top of text that was still there.
        AtomicBoolean broken = new AtomicBoolean();
        TextEditor editor = new TextEditor();
        CommandHistory history = new CommandHistory();
        Command flaky = new Command() {
            @Override
            public void execute() {
                failIf(broken.get());
                editor.append("B");
            }

            @Override
            public void undo() {
                failIf(broken.get());
                editor.deleteLast(1);
            }
        };
        history.execute(new AppendCommand(editor, "A"));
        history.execute(flaky);

        broken.set(true);
        assertThrows(IllegalStateException.class, history::undo);
        assertFalse(history.canRedo());
        broken.set(false);
        assertTrue(history.undo());
        assertEquals("A", editor.text());

        broken.set(true);
        assertThrows(IllegalStateException.class, history::redo);
        assertTrue(history.canRedo());
        broken.set(false);
        assertTrue(history.redo());
        assertEquals("AB", editor.text());
    }

    private static void failIf(boolean broken) {
        if (broken) {
            throw new IllegalStateException("disk full");
        }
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

    private static String down() {
        throw new IllegalStateException("down");
    }

    @Test
    void circuitIgnoresTheLateOutcomeOfACallFromAnEarlierState() {
        // Bug: a slow call that started before the breaker opened closed it again when it returned.
        CircuitBreaker cb = new CircuitBreaker(1, 100, () -> 0);
        cb.call(() -> assertThrows(IllegalStateException.class, () -> cb.call(NamedBugRegressionTest::down)));
        assertEquals(CircuitState.OPEN, cb.state());
    }

    @Test
    void circuitLateFailureDoesNotRestartTheResetTimeout() {
        // Bug: every late failure moved openedAt, so slow calls kept the breaker open.
        AtomicLong now = new AtomicLong();
        CircuitBreaker cb = new CircuitBreaker(1, 100, now::get);
        assertThrows(IllegalStateException.class, () -> cb.call(() -> {
            assertThrows(IllegalStateException.class, () -> cb.call(NamedBugRegressionTest::down)); // OPEN at 0
            now.set(60);
            return down();
        }));
        now.set(100);
        assertEquals("ok", cb.call(() -> "ok"));
    }

    @Test
    void circuitLetsOnlyOneTrialThroughWhileHalfOpen() {
        // Bug: every caller that came during the trial reached the service that was just recovering.
        AtomicLong now = new AtomicLong();
        CircuitBreaker cb = new CircuitBreaker(1, 100, now::get);
        assertThrows(IllegalStateException.class, () -> cb.call(NamedBugRegressionTest::down));
        now.set(100);
        assertEquals("trial", cb.call(() -> {
            assertThrows(CircuitOpenException.class, () -> cb.call(() -> "second caller"));
            return "trial";
        }));
        assertEquals(CircuitState.CLOSED, cb.state());
    }

    @Test
    void circuitTrialThatEndsWithAnErrorReopensTheBreaker() {
        // Bug: only RuntimeException was caught, so an Error left the breaker HALF_OPEN for good.
        AtomicLong now = new AtomicLong();
        CircuitBreaker cb = new CircuitBreaker(1, 100, now::get);
        assertThrows(IllegalStateException.class, () -> cb.call(NamedBugRegressionTest::down));
        now.set(100);
        assertThrows(StackOverflowError.class, () -> cb.call(() -> {
            throw new StackOverflowError();
        }));
        assertEquals(CircuitState.OPEN, cb.state());
        now.set(200);
        assertEquals("ok", cb.call(() -> "ok"));
    }

    @Test
    void circuitTrialThatEndsWithASneakyCheckedExceptionReopensTheBreaker() {
        // Bug: a checked exception can leave a Supplier (generics erase the throws clause; Lombok and
        // Kotlin do the same), and "RuntimeException | Error" let it pass: HALF_OPEN for good.
        AtomicLong now = new AtomicLong();
        CircuitBreaker cb = new CircuitBreaker(1, 100, now::get);
        assertThrows(IllegalStateException.class, () -> cb.call(NamedBugRegressionTest::down));
        now.set(100);
        assertThrows(IOException.class, () -> cb.call(() -> {
            throw NamedBugRegressionTest.<RuntimeException>sneaky(new IOException("connection reset"));
        }));
        assertEquals(CircuitState.OPEN, cb.state());
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> E sneaky(Throwable t) throws E {
        throw (E) t;
    }

    @Test
    void sagaResultCarriesTheErrorOfTheFailedStep() {
        // Bug: the exception was caught and dropped, so nobody could see why the saga had failed.
        IllegalStateException declined = new IllegalStateException("card declined");
        SagaResult failed = new SagaOrchestrator(List.of(SagaStep.of("charge", () -> {
            throw declined;
        }, () -> { }))).run();
        assertEquals(new SagaResult(SagaStatus.COMPENSATED, List.of("fail:charge"), declined), failed);
        assertNull(new SagaOrchestrator(List.of()).run().error());
    }

    @Test
    void gatewayResponseHasOneRequestIdEvenIfTheServiceSetsItsOwn() {
        // Bug: a service that answered with "x-request-id" gave the response two ids.
        ApiGateway gateway = new ApiGateway(new Router().addRoute("/", "any"))
                .register("any", r -> GatewayResponse.of(200, "").withHeader("x-request-id", "other"));
        assertEquals(Map.of(ApiGateway.REQUEST_ID_HEADER, "req-1"), gateway.handle(GatewayRequest.get("/")).headers());
    }

    @Test
    void gatewayGivesARequestOneIdWhateverTheHeaderSpelling() {
        // Bug: "x-request-id" was not recognised, so the service saw two ids; an empty id was kept.
        ApiGateway gateway = new ApiGateway(new Router().addRoute("/", "any"))
                .register("any", r -> GatewayResponse.of(200, r.headers().toString()));
        GatewayResponse kept = gateway.handle(GatewayRequest.get("/").withHeader("x-request-id", "trace-1"));
        assertEquals("{X-Request-Id=trace-1}", kept.body());
        assertEquals("trace-1", kept.headers().get(ApiGateway.REQUEST_ID_HEADER));
        GatewayResponse generated = gateway.handle(GatewayRequest.get("/").withHeader("X-Request-Id", ""));
        assertEquals("{X-Request-Id=req-1}", generated.body());
    }
}
