package unit.microservices.correlationid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import microservices.correlationid.CorrelationId;
import microservices.correlationid.CorrelationMiddleware;
import microservices.correlationid.Handler;
import microservices.correlationid.Request;
import microservices.correlationid.RequestContext;
import microservices.correlationid.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Unit tests for CorrelationMiddleware.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CorrelationMiddlewareTest {

    private final List<String> lines = new ArrayList<>();
    private final List<RequestContext> seen = new ArrayList<>();

    private CorrelationMiddleware middleware(CorrelationMiddleware.LogFormat format) {
        return new CorrelationMiddleware("orders", CorrelationId.sequentialIds("ord-"), () -> 7,
                (s, line) -> lines.add(s + "|" + line), format);
    }

    private Response handle(Request request, RequestContext ctx) {
        seen.add(ctx);
        ctx.log("info", "handled", Map.of("path", request.path()));
        return new Response(200, Map.of("x-correlation-id", "handler-tried-to-change-it"), "ok");
    }

    @Test
    void validation() {
        assertTrue(CorrelationId.isValidCorrelationId("abc"));
        assertTrue(CorrelationId.isValidCorrelationId("a".repeat(64)));
        assertTrue(CorrelationId.isValidCorrelationId("A.b_c-9"));
        for (String bad : new String[] {"", "a".repeat(65), "a b", "a\nb", "caf\u00e9", null}) {
            assertFalse(CorrelationId.isValidCorrelationId(bad), String.valueOf(bad));
        }
    }

    @Test
    void sequentialIds() {
        Supplier<String> ids = CorrelationId.sequentialIds("cid-");
        assertEquals(List.of("cid-1", "cid-2"), List.of(ids.get(), ids.get()));
    }

    @Test
    void missingHeaderGetsAGeneratedIdEchoedInTheResponse() {
        Response r = middleware(CorrelationMiddleware.LogFormat.KV).wrap(this::handle).handle(new Request("GET", "/orders"));
        assertEquals(Map.of(CorrelationId.CORRELATION_HEADER, "ord-1"), r.headers());
        assertEquals(List.of("orders|ts=7 level=INFO msg=handled correlation_id=ord-1 path=/orders"), lines);
    }

    @Test
    void validHeaderIsReusedCaseInsensitively() {
        Response r = middleware(CorrelationMiddleware.LogFormat.KV).wrap(this::handle)
                .handle(new Request("GET", "/", Map.of("x-CORRELATION-id", "abc"), ""));
        assertEquals("abc", seen.get(0).correlationId());
        assertEquals("abc", r.header(CorrelationId.CORRELATION_HEADER));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "a b", "a\r\nb", "xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx"})
    void invalidHeaderIsReplacedAndAWarningLogged(String bad) {
        Response r = middleware(CorrelationMiddleware.LogFormat.JSON).wrap(this::handle)
                .handle(new Request("GET", "/", Map.of(CorrelationId.CORRELATION_HEADER, bad), ""));
        assertEquals("ord-1", r.header(CorrelationId.CORRELATION_HEADER));
        assertEquals("orders|{\"ts\":7,\"level\":\"WARN\",\"msg\":\"invalid correlation id replaced\","
                + "\"correlation_id\":\"ord-1\"}", lines.get(0));
        if (!bad.isEmpty()) {
            assertTrue(lines.stream().noneMatch(l -> l.contains(bad)));
        }
    }

    @Test
    void handlerSeesTheIdInItsRequestHeaders() {
        List<Request> received = new ArrayList<>();
        new CorrelationMiddleware("s", CorrelationId.sequentialIds("g-"), () -> 0, (s, l) -> { })
                .wrap((req, ctx) -> {
                    received.add(req);
                    return Response.of(204, "");
                })
                .handle(new Request("GET", "/", Map.of("X-CORRELATION-ID", "bad id"), ""));
        assertEquals(Map.of(CorrelationId.CORRELATION_HEADER, "g-1"), received.get(0).headers());
    }

    @Test
    void downstreamCallCarriesTheSameId() {
        List<String> ids = new ArrayList<>();
        Handler pay = new CorrelationMiddleware("payments", CorrelationId.sequentialIds("pay-"), () -> 0, (s, l) -> { })
                .wrap((req, ctx) -> {
                    ids.add(ctx.correlationId());
                    return Response.of(200, "");
                });
        new CorrelationMiddleware("orders", CorrelationId.sequentialIds("ord-"), () -> 0, (s, l) -> { })
                .wrap((req, ctx) -> {
                    Request out = ctx.outgoing(new Request("POST", "/pay", Map.of("x-correlation-id", "stale"), ""));
                    assertEquals(Map.of(CorrelationId.CORRELATION_HEADER, ctx.correlationId()), out.headers());
                    return ctx.call(pay, new Request("POST", "/pay"));
                })
                .handle(new Request("GET", "/"));
        assertEquals(List.of("ord-1"), ids);
    }

    @Test
    void logOverridesACorrelationIdFieldAndRejectsUnknownLevels() {
        middleware(CorrelationMiddleware.LogFormat.KV).wrap((req, ctx) -> {
            ctx.log("ERROR", "boom", Map.of("correlation_id", "forged"));
            assertThrows(IllegalArgumentException.class, () -> ctx.log("FATAL", "nope"));
            return Response.of(500, "");
        }).handle(new Request("GET", "/"));
        assertEquals(List.of("orders|ts=7 level=ERROR msg=boom correlation_id=ord-1"), lines);
    }
}
