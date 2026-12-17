package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java9.completablefuture.CompletableFutureAdditionsExample;
import com.tutorials.java9.flow.FlowExample;
import com.tutorials.java9.varhandles.MethodHandlesExample;
import com.tutorials.java9.varhandles.VarHandleExample;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for Java 9 concurrency additions: CompletableFuture timeouts and factories
 * (JEP 266), the Flow / SubmissionPublisher reactive interfaces (JEP 266), VarHandles (JEP 193)
 * and the new method-handle combinators (JEP 274).
 *
 * <p>Concurrent code is tested through outcomes that are deterministic (final counts, the
 * order of events seen by one subscriber), never through timing or thread names.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ConcurrencyAdditionsTest {

    @Test
    void orTimeoutAndCompleteOnTimeout() {
        assertEquals("CompletionException caused by TimeoutException", CompletableFutureAdditionsExample.orTimeoutFails());
        assertEquals("cached-answer", CompletableFutureAdditionsExample.completeOnTimeoutFallback());
        assertEquals("fast", CompletableFutureAdditionsExample.timeoutIgnoredWhenAlreadyDone());
    }

    @Test
    void delayedExecutorWaitsAtLeastTheDelay() {
        assertTrue(CompletableFutureAdditionsExample.delayedExecutorWaits(50));
    }

    @Test
    void newFactoriesAndDefensiveCopies() {
        assertEquals("recovered from down", CompletableFutureAdditionsExample.failedFutureRecovered());
        assertEquals("copy done=true, original done=false", CompletableFutureAdditionsExample.copyIsDefensive());
        assertTrue(CompletableFutureAdditionsExample.minimalStageIsReadOnly().startsWith("complete() -> UnsupportedOperationException"));
        assertEquals("filled in later", CompletableFutureAdditionsExample.completeAsync());
    }

    @Test
    void subscriberControlsDemandWithRequest() throws InterruptedException {
        List<String> log = FlowExample.publishWithBackPressure(List.of("a", "b", "c"), 2);
        assertEquals(List.of("subscribed, request(2)", "item a", "item b", "request(2)", "item c", "complete"), log);
    }

    @Test
    void emptyPublisherOnlyCompletes() throws InterruptedException {
        assertEquals(List.of("subscribed, request(1)", "complete"), FlowExample.publishWithBackPressure(List.of(), 1));
    }

    @Test
    void processorTransformsAndErrorsPropagate() throws InterruptedException {
        assertEquals(List.of("A", "B"), FlowExample.pipeline(List.of("a", "b")));
        assertEquals(List.of("subscribed, request(10)", "error upstream broke"), FlowExample.failure());
    }

    @Test
    void varHandleAtomicsAreLossless() throws InterruptedException {
        assertEquals(40_000, VarHandleExample.concurrentIncrements(4, 10_000));
        assertEquals(42, VarHandleExample.releaseAcquirePublication());
    }

    @Test
    void varHandleCompareAndSet() {
        VarHandleExample.Counter c = new VarHandleExample.Counter();
        assertTrue(c.compareAndSet(0, 5));
        assertFalse(c.compareAndSet(0, 6));
        assertEquals(5, c.getAndIncrement());
        assertEquals(6, c.get());
        assertEquals("cas(1,20->21)=true, cas(2,99->100)=false, getAndAdd(0,+5) returned 10, array=[15, 21, 30]",
                VarHandleExample.arrayElements());
        assertEquals("varType=int, coordinates=[Counter], supports CAS: true", VarHandleExample.describeHandle());
    }

    @Test
    void methodHandleCombinators() throws Throwable {
        assertEquals(4, MethodHandlesExample.arrayHandles(4));
        assertEquals(0, MethodHandlesExample.arrayHandles(0));
        assertEquals(30, MethodHandlesExample.sumOfSquaresLoop(5));
        assertEquals(0, MethodHandlesExample.sumOfSquaresLoop(0));
        assertEquals("result | target cleanup(no error)", MethodHandlesExample.tryFinally(false));
        assertEquals("threw boom | target cleanup(error)", MethodHandlesExample.tryFinally(true));
        assertEquals("empty(int) returns null, asType(void) type (String)void", MethodHandlesExample.emptyAndDiscard());
    }
}
