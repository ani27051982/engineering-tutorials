package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java19.collectionsizing.PresizedCollections;
import com.tutorials.java19.threadapis.ThreadApis;
import java.io.File;
import java.lang.reflect.Constructor;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Jvm;

/**
 * Regression suite, part 2: named tests for behaviour Java 19 introduced or changed.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehaviourRegressionTest {

    @Test
    void executorServiceIsAutoCloseableSinceJava19() {
        assertTrue(AutoCloseable.class.isAssignableFrom(ExecutorService.class));
    }

    @Test
    void forkJoinCommonPoolCloseDoesNothing() {
        // close() on the common pool must not shut it down (it is shared by the whole JVM).
        ForkJoinPool.commonPool().close();
        assertEquals(42, ForkJoinPool.commonPool().submit(() -> 42).join());
    }

    @Test
    void forkJoinTaskReportsStateToo() {
        ForkJoinTask<Integer> task = ForkJoinPool.commonPool().submit(() -> 7);
        task.join();
        assertEquals(Future.State.SUCCESS, task.state());
        assertEquals(7, task.resultNow());
    }

    @Test
    void resultNowOnFailedFutureThrowsIllegalStateNotExecutionException() {
        CompletableFuture<Object> failed = CompletableFuture.failedFuture(new RuntimeException());
        assertThrows(IllegalStateException.class, failed::resultNow);
    }

    @Test
    void newHashMapSizesForEntriesNotBuckets() {
        // The table is private, so a child JVM opens java.util and reads the real sizes. Each line
        // is: expected entries, buckets of new HashMap<>(n), buckets of HashMap.newHashMap(n).
        Jvm.Result result = Jvm.run("--add-opens=java.base/java.util=ALL-UNNAMED", "-cp",
                Jvm.mainClasses() + File.pathSeparator + Path.of("target", "test-classes").toAbsolutePath(),
                "support.HashTableSizeProbe", "12", "13", "96", "97", "100");
        assertEquals(0, result.exitCode, result.toString());
        assertEquals("12 16 16\n13 16 32\n96 128 128\n97 128 256\n100 128 256\n", result.stdout);
        // The lesson's own arithmetic says the same.
        for (String line : result.stdout.split("\n")) {
            String[] sizes = line.split(" ");
            int expected = Integer.parseInt(sizes[0]);
            assertEquals(Integer.parseInt(sizes[1]), PresizedCollections.tableSizeFor(expected), line);
            assertEquals(Integer.parseInt(sizes[2]), PresizedCollections.capacityFor(expected), line);
        }
    }

    @Test
    void localeConstructorsAreDeprecated() throws Exception {
        Constructor<Locale> constructor = Locale.class.getConstructor(String.class, String.class);
        assertNotNull(constructor.getAnnotation(Deprecated.class));
    }

    @Test
    void threadGetIdIsDeprecatedInFavourOfThreadId() throws Exception {
        assertNotNull(Thread.class.getMethod("getId").getAnnotation(Deprecated.class));
        assertTrue(ThreadApis.idsAgree(Thread.currentThread()));
    }

    @Test
    void joinDurationRejectsUnstartedThread() throws Exception {
        assertEquals("IllegalThreadStateException", ThreadApis.joinUnstarted());
    }

    @Test
    void integerCompressExpandRoundTrip() {
        int mask = 0xF0F0_F0F0;
        assertEquals(0xA0B0_C0D0, Integer.expand(Integer.compress(0xAABB_CCDD, mask), mask));
    }

    @Test
    void unicode14ScriptIsKnown() {
        assertEquals(Character.UnicodeScript.VITHKUQI, Character.UnicodeScript.forName("Vithkuqi"));
    }

    @Test
    void stdoutEncodingFollowsTheCommandLine() {
        // Java 19: -Dstdout.encoding decides how System.out encodes.
        Jvm.Result result = Jvm.run("-Dstdout.encoding=UTF-16BE", "-cp", Jvm.mainClasses().toString(),
                "com.tutorials.java19.unicodeandconsole.StdoutEncodingProbe");
        assertEquals(0, result.exitCode, result.toString());
        // UTF-16BE: every ASCII character is preceded by a zero byte.
        assertTrue(result.stdout.startsWith("\0U\0T\0F"), result.stdout);
    }

    @Test
    void abstractExecutorServiceInheritsDefaultClose() {
        // close() is a default method, so every existing ExecutorService implementation gets it.
        assertTrue(java.util.Arrays.stream(AbstractExecutorService.class.getDeclaredMethods())
                .noneMatch(m -> m.getName().equals("close")));
    }

    /**
     * Java 19 (JDK-4511638) made {@code Double.toString} / {@code Float.toString} return the
     * shortest decimal that rounds back to the same value. Before 19, 2e23 printed as
     * "1.9999999999999998E23"; code or tests that compared printed doubles may see changes.
     */
    @Test
    void doubleToStringIsShortestSinceJava19() {
        assertEquals("2.0E23", Double.toString(2e23));
        assertEquals(2e23, Double.parseDouble(Double.toString(2e23)));
    }
}
