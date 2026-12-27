package unit.creational.singleton;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import creational.singleton.AppConfig;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for AppConfig.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class AppConfigTest {

    // Without this reset, a value set in one test would leak into the next: the testability cost
    // of a singleton, made explicit.
    @BeforeEach
    void reset() {
        AppConfig.resetForTesting();
    }

    @Test
    void sameInstanceEveryTime() {
        assertSame(AppConfig.getInstance(), AppConfig.getInstance());
        assertEquals(1, AppConfig.creationCount());
    }

    @Test
    void lazyNothingCreatedBeforeFirstUse() {
        assertEquals(0, AppConfig.creationCount());
        AppConfig.getInstance();
        assertEquals(1, AppConfig.creationCount());
    }

    @Test
    void hasDefaults() {
        AppConfig config = AppConfig.getInstance();
        assertEquals("dev", config.get("app.env").orElseThrow());
        assertTrue(config.get("missing").isEmpty());
        assertEquals("fallback", config.getOrDefault("missing", "fallback"));
    }

    @Test
    void setIsVisibleThroughEveryReference() {
        AppConfig.getInstance().set("feature.x", "on");
        assertEquals("on", AppConfig.getInstance().get("feature.x").orElseThrow());
    }

    @Test
    void resetGivesFreshInstanceWithDefaults() {
        AppConfig first = AppConfig.getInstance();
        first.set("app.env", "prod");
        AppConfig.resetForTesting();
        AppConfig second = AppConfig.getInstance();
        assertNotSame(first, second);
        assertEquals("dev", second.get("app.env").orElseThrow());
    }

    @Test
    void rejectsBlankKeyAndNullValue() {
        AppConfig config = AppConfig.getInstance();
        assertThrows(IllegalArgumentException.class, () -> config.set(" ", "v"));
        assertThrows(IllegalArgumentException.class, () -> config.set("k", null));
    }

    @RepeatedTest(50) // one round can pass by luck even without the lock
    void concurrentFirstCallsCreateExactlyOneInstance() throws Exception {
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Callable<AppConfig>> tasks = IntStream.range(0, threads)
                    .<Callable<AppConfig>>mapToObj(i -> () -> {
                        start.await(); // release all threads at once to maximise the race
                        return AppConfig.getInstance();
                    })
                    .toList();
            List<Future<AppConfig>> futures = tasks.stream().map(pool::submit).toList();
            start.countDown();
            Set<AppConfig> seen = ConcurrentHashMap.newKeySet();
            for (Future<AppConfig> f : futures) {
                seen.add(f.get());
            }
            assertEquals(1, seen.size());
            assertEquals(1, AppConfig.creationCount());
        } finally {
            pool.shutdownNow();
        }
    }
}
