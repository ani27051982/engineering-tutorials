package unit.microservices.fallback;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import microservices.fallback.FallbackChain;
import microservices.fallback.FallbackResult;
import microservices.fallback.FallbackSource;
import microservices.fallback.NoFallbackLeftException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for FallbackChain.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FallbackChainTest {

    private final AtomicBoolean healthy = new AtomicBoolean(true);
    private final AtomicInteger version = new AtomicInteger();
    private final Function<String, String> engine = user -> {
        if (!healthy.get()) {
            throw new IllegalStateException("engine down");
        }
        return "recs-" + user + "-v" + version.incrementAndGet();
    };

    @Test
    void primarySuccessIsReturnedAndCached() {
        FallbackChain<String> chain = new FallbackChain<>(engine, () -> "bestsellers");
        assertEquals(new FallbackResult<>("recs-u1-v1", FallbackSource.PRIMARY), chain.get("u1"));
        assertEquals(Optional.of("recs-u1-v1"), chain.cached("u1"));
    }

    @Test
    void failureServesLastKnownGoodThenRefreshes() {
        FallbackChain<String> chain = new FallbackChain<>(engine, () -> "bestsellers");
        chain.get("u1");
        healthy.set(false);
        assertEquals(new FallbackResult<>("recs-u1-v1", FallbackSource.CACHE), chain.get("u1"));
        healthy.set(true);
        chain.get("u1");
        healthy.set(false);
        assertEquals("recs-u1-v2", chain.get("u1").value());
    }

    @Test
    void cacheMissUsesTheDefaultWhichIsNotCached() {
        healthy.set(false);
        FallbackChain<String> chain = new FallbackChain<>(engine, () -> "bestsellers");
        assertEquals(new FallbackResult<>("bestsellers", FallbackSource.DEFAULT), chain.get("u9"));
        assertEquals(Optional.empty(), chain.cached("u9"));
    }

    @Test
    void failingDefaultMovesOnToAnErrorListingEveryStep() {
        healthy.set(false);
        FallbackChain<String> chain = new FallbackChain<>(engine, () -> {
            throw new IllegalStateException("defaults file missing");
        });
        NoFallbackLeftException e = assertThrows(NoFallbackLeftException.class, () -> chain.get("u1"));
        assertEquals(Map.of(FallbackSource.PRIMARY, "engine down", FallbackSource.CACHE, "no cached value",
                FallbackSource.DEFAULT, "defaults file missing"), e.failures());
        assertEquals(503, e.httpStatus());
        assertEquals("primary", FallbackSource.PRIMARY.value());
    }

    @Test
    void withoutDefaultAMissIsAnError() {
        healthy.set(false);
        NoFallbackLeftException e = assertThrows(NoFallbackLeftException.class,
                () -> new FallbackChain<>(engine).get("u1"));
        assertEquals("u1", e.key());
        assertEquals("no default configured", e.failures().get(FallbackSource.DEFAULT));
    }
}
