package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.payments.idempotency.IdempotencyKeyReusedException;
import com.tutorials.payments.idempotency.IdempotencyStore;
import com.tutorials.payments.idempotency.IdempotentResult;
import com.tutorials.payments.idempotency.RequestInProgressException;
import com.tutorials.payments.support.ManualClock;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Example 1: idempotency keys.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class IdempotencyStoreTest {

    private final ManualClock clock = new ManualClock(Instant.parse("2026-05-01T09:00:00Z"));
    private final IdempotencyStore store = new IdempotencyStore(clock, Duration.ofHours(24));
    private final AtomicInteger runs = new AtomicInteger();

    @Test
    void aRetryWithTheSameKeyReplaysTheFirstResultWithoutRunningAgain() {
        String fp = IdempotencyStore.fingerprint("m1", 2000);
        IdempotentResult<Integer> first = store.execute("k1", fp, runs::incrementAndGet);
        IdempotentResult<Integer> second = store.execute("k1", fp, runs::incrementAndGet);
        assertEquals(1, first.value());
        assertFalse(first.replayed());
        assertEquals(1, second.value());
        assertTrue(second.replayed());
        assertEquals(1, runs.get());
    }

    @Test
    void reusingAKeyWithADifferentRequestIsRefused() {
        store.execute("k1", IdempotencyStore.fingerprint("m1", 2000), runs::incrementAndGet);
        assertThrows(IdempotencyKeyReusedException.class,
                () -> store.execute("k1", IdempotencyStore.fingerprint("m1", 3000), runs::incrementAndGet));
        assertEquals(1, runs.get());
    }

    @Test
    void aDuplicateArrivingWhileTheFirstRunsIsToldToWait() {
        String fp = IdempotencyStore.fingerprint("x");
        // The nested call plays a second request arriving while the first is still running.
        assertThrows(RequestInProgressException.class,
                () -> store.execute("k1", fp, () -> store.execute("k1", fp, runs::incrementAndGet)));
        assertEquals(0, runs.get());
    }

    @Test
    void aFailedOperationReleasesTheKeySoTheClientCanRetry() {
        String fp = IdempotencyStore.fingerprint("x");
        assertThrows(IllegalStateException.class, () -> store.execute("k1", fp, () -> {
            throw new IllegalStateException("boom");
        }));
        assertEquals(1, store.execute("k1", fp, runs::incrementAndGet).value());
    }

    @Test
    void keysExpireAfterTheirTimeToLive() {
        String fp = IdempotencyStore.fingerprint("x");
        store.execute("k1", fp, runs::incrementAndGet);
        clock.advance(Duration.ofHours(24).minusSeconds(1));
        assertTrue(store.execute("k1", fp, runs::incrementAndGet).replayed());
        clock.advance(Duration.ofSeconds(1));
        assertFalse(store.execute("k1", fp, runs::incrementAndGet).replayed());
        assertEquals(2, runs.get());
        assertEquals(1, store.size());
    }

    @Test
    void claimingANewKeyDropsEveryExpiredOneSoMemoryIsBounded() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-05-01T09:00:00Z"));
        IdempotencyStore keys = new IdempotencyStore(new Clock() {
            @Override
            public Instant instant() {
                return now.get();
            }

            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }
        }, Duration.ofHours(24));
        for (int i = 0; i < 100; i++) {
            keys.execute("k" + i, "fp", runs::incrementAndGet);
        }
        Instant start = now.get();
        now.set(start.plus(Duration.ofDays(2)));
        keys.execute("new", "fp", runs::incrementAndGet);
        // Look at the store as of the first day again: what is still held would be replayed.
        now.set(start.plusSeconds(1));
        assertEquals(1, keys.size(), "only the new key is held");
        assertFalse(keys.execute("k0", "fp", runs::incrementAndGet).replayed());
    }

    @Test
    void anOperationThatOutlastsItsKeyDoesNotTouchTheNextClaim() {
        IdempotentResult<Integer> late = store.execute("k1", "fp", () -> {
            clock.advance(Duration.ofHours(25)); // the claim has expired while the operation still runs
            return store.execute("k1", "fp", () -> 2).value() - 1;
        });
        assertEquals(1, late.value());
        assertEquals(2, store.execute("k1", "fp", () -> 3).value(), "the later claim keeps its own result");
    }

    @Test
    void fingerprintsLengthPrefixFieldsSoConcatenationCannotCollide() {
        assertNotEquals(IdempotencyStore.fingerprint("ab", "c"), IdempotencyStore.fingerprint("a", "bc"));
        assertEquals(64, IdempotencyStore.fingerprint("a").length());
        assertThrows(IllegalArgumentException.class, () -> store.execute(" ", "fp", runs::incrementAndGet));
    }
}
