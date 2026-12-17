package unit.microservices.distributedtracing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import microservices.distributedtracing.Propagation;
import microservices.distributedtracing.SequentialIdGenerator;
import microservices.distributedtracing.Span;
import microservices.distributedtracing.SpanCollector;
import microservices.distributedtracing.SpanContext;
import microservices.distributedtracing.SpanData;
import microservices.distributedtracing.SpanEndedException;
import microservices.distributedtracing.SpanStatus;
import microservices.distributedtracing.TraceException;
import microservices.distributedtracing.TraceNode;
import microservices.distributedtracing.TraceTree;
import microservices.distributedtracing.Tracer;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Unit tests for Tracer.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class TracerTest {

    private static final String TRACE = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String SPAN = "00f067aa0ba902b7";

    private final AtomicLong clock = new AtomicLong();
    private final SpanCollector collector = new SpanCollector();
    private final Tracer tracer = new Tracer("gateway", clock::get, new SequentialIdGenerator(), collector);

    @Test
    void sequentialIdsHaveW3cLengthsAndStartAtOne() {
        SequentialIdGenerator ids = new SequentialIdGenerator();
        assertEquals("0".repeat(31) + "1", ids.nextTraceId());
        assertEquals("0".repeat(15) + "1", ids.nextSpanId());
        assertEquals("0".repeat(15) + "2", ids.nextSpanId());
        assertEquals("0".repeat(31) + "2", ids.nextTraceId());
    }

    @Test
    void rootSpanStartsANewSampledTrace() {
        clock.set(10);
        Span span = tracer.startSpan("GET /checkout");
        assertNull(span.parentId());
        assertEquals(new SpanContext("0".repeat(31) + "1", "0".repeat(15) + "1", true), span.context());
        assertEquals(10, span.startMs());
        assertEquals(SpanStatus.UNSET, span.status());
    }

    @Test
    void childSpanJoinsTheParentTrace() {
        Span root = tracer.startSpan("root");
        Span child = tracer.startSpan("child", root.context());
        assertEquals(root.traceId(), child.traceId());
        assertEquals(root.spanId(), child.parentId());
    }

    @Test
    void endExportsAnImmutableCopyWithDuration() {
        Span span = tracer.startSpan("POST /orders");
        span.setAttribute("order_id", "42");
        span.setAttribute("order_id", "43");
        span.setStatus("OK");
        clock.addAndGet(25);
        SpanData data = span.end();
        assertEquals(List.of(data), collector.spans());
        assertEquals(25, data.durationMs());
        assertEquals(Map.of("order_id", "43"), data.attributes());
        assertEquals(SpanStatus.OK, data.status());
        assertEquals("gateway", data.service());
    }

    @Test
    void endedSpanRejectsChangesAndSecondEnd() {
        Span span = tracer.startSpan("x");
        span.end();
        assertThrows(SpanEndedException.class, span::end);
        assertThrows(SpanEndedException.class, () -> span.setAttribute("k", "v"));
        assertThrows(SpanEndedException.class, () -> span.setStatus(SpanStatus.ERROR));
        assertEquals(1, collector.spans().size());
    }

    @Test
    void unknownStatusIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> tracer.startSpan("x").setStatus("BROKEN"));
    }

    @Test
    void unsampledSpanPropagatesButIsNotExported() {
        Span span = tracer.startSpan("x", new SpanContext(TRACE, SPAN, false));
        Span child = tracer.startSpan("y", span.context());
        assertFalse(child.context().sampled());
        child.end();
        span.end();
        assertTrue(collector.spans().isEmpty());
    }

    @Test
    void parsesValidHeadersAndKeepsOnlyTheSampledBit() {
        assertEquals(Optional.of(new SpanContext(TRACE, SPAN, true)),
                Propagation.parseTraceparent("00-" + TRACE + "-" + SPAN + "-01"));
        assertEquals(Optional.of(new SpanContext(TRACE, SPAN, false)),
                Propagation.parseTraceparent("00-" + TRACE + "-" + SPAN + "-00"));
        assertEquals("00-" + TRACE + "-" + SPAN + "-01", Propagation.formatTraceparent(
                Propagation.parseTraceparent("00-" + TRACE + "-" + SPAN + "-03").orElseThrow()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"00-4BF92F3577B34DA6A3CE929D0E0E4736-00f067aa0ba902b7-01",
        "00-00000000000000000000000000000000-00f067aa0ba902b7-01",
        "00-4bf92f3577b34da6a3ce929d0e0e4736-0000000000000000-01",
        "01-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01",
        "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-0g",
        "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01 ", ""})
    void rejectsInvalidHeaders(String header) {
        assertEquals(Optional.empty(), Propagation.parseTraceparent(header));
    }

    @Test
    void injectReplacesOtherCasedHeaderAndExtractIgnoresCase() {
        Map<String, String> headers = new HashMap<>(Map.of("TraceParent", "stale", "accept", "json"));
        Propagation.inject(new SpanContext(TRACE, SPAN, true), headers);
        assertEquals(Map.of("traceparent", "00-" + TRACE + "-" + SPAN + "-01", "accept", "json"), headers);
        assertEquals(Optional.of(new SpanContext(TRACE, SPAN, true)),
                Propagation.extract(Map.of("TRACEPARENT", "00-" + TRACE + "-" + SPAN + "-01")));
        assertEquals(Optional.empty(), Propagation.extract(Map.of()));
    }

    @Test
    void startSpanFromHeadersContinuesOrRestarts() {
        Span joined = tracer.startSpanFromHeaders("a", Map.of("traceparent", "00-" + TRACE + "-" + SPAN + "-01"));
        assertEquals(TRACE, joined.traceId());
        assertEquals(SPAN, joined.parentId());
        Span fresh = tracer.startSpanFromHeaders("b", Map.of("traceparent", "garbage"));
        assertNull(fresh.parentId());
    }

    private static SpanData data(String id, String parent, String name, long start, long end) {
        return new SpanData(TRACE, id, parent, name, "svc", start, end, SpanStatus.UNSET);
    }

    @Test
    void buildTraceNestsChildrenInStartOrder() {
        TraceTree tree = TraceTree.buildTrace(List.of(data("c", "a", "late", 5, 9), data("a", null, "root", 0, 10),
                data("b", "a", "early", 1, 3)));
        assertEquals(List.of("svc:root 10ms", "  svc:early 2ms", "  svc:late 4ms"), tree.render());
        assertEquals(List.of("root", "late"), tree.criticalPath().stream().map(n -> n.span().name()).toList());
        assertEquals(10, tree.roots().get(0).durationMs());
    }

    @Test
    void orphanBecomesAnExtraRootAndErrorsAreRendered() {
        TraceTree tree = TraceTree.buildTrace(List.of(data("b", "missing", "orphan", 2, 3),
                new SpanData(TRACE, "a", null, "pay", "payments", 0, 4, SpanStatus.ERROR)));
        assertEquals(List.of("payments:pay 4ms ERROR", "svc:orphan 1ms"), tree.render());
        assertEquals(List.of("pay", "orphan"), tree.roots().stream().map(TraceNode::span).map(SpanData::name).toList());
    }

    @Test
    void buildTraceRejectsBadInput() {
        assertThrows(TraceException.class, () -> TraceTree.buildTrace(List.of()));
        assertThrows(TraceException.class, () -> TraceTree.buildTrace(List.of(data("a", null, "x", 0, 1),
                data("a", null, "y", 0, 1))));
        assertThrows(TraceException.class, () -> TraceTree.buildTrace(List.of(data("a", null, "x", 0, 1),
                new SpanData("f".repeat(32), "b", null, "y", "s", 0, 1, SpanStatus.OK))));
        assertThrows(TraceException.class, () -> TraceTree.buildTrace(List.of(data("a", null, "x", 0, 9),
                data("b", "c", "y", 1, 2), data("c", "b", "z", 1, 2))));
    }

    @Test
    void collectorGroupsByTraceInFirstSeenOrder() {
        Span first = tracer.startSpan("one");
        Span second = tracer.startSpan("two");
        second.end();
        first.end();
        assertEquals(List.of(second.traceId(), first.traceId()), collector.traceIds());
        assertEquals(List.of("one"), collector.trace(first.traceId()).stream().map(SpanData::name).toList());
    }
}
