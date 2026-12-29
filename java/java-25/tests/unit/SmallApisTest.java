package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java25.forkjoin.ForkJoinSchedulingExample;
import com.tutorials.java25.ioapis.ReaderApisExample;
import com.tutorials.java25.mathapis.ExactArithmeticExample;
import com.tutorials.java25.securityapis.ShakeDigestExample;
import com.tutorials.java25.zipapis.InflaterDeflaterExample;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.DataFormatException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the smaller Java 25 API additions: Reader/CharSequence methods, exact Math
 * operations, AutoCloseable Inflater/Deflater, ForkJoinPool scheduling and SHAKE digests.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SmallApisTest {

    /** Reader.readAllAsString / readAllLines and CharSequence.getChars. */
    @Nested
    class ReaderApis {

        @Test
        void readsEverything() {
            assertEquals("a\nb\n", ReaderApisExample.readAll("a\nb\n"));
        }

        @Test
        void emptyReaderGivesEmptyString() {
            assertEquals("", ReaderApisExample.readAll(""));
        }

        @Test
        void readAllLinesStartsAtTheCurrentPositionAndHandlesAllTerminators() {
            assertEquals(List.of("b", "c", "d"), ReaderApisExample.linesAfter("a\nb\rc\r\nd", 2));
        }

        @Test
        void getCharsWorksOnAnyCharSequence() {
            assertArrayEquals("uff".toCharArray(), ReaderApisExample.copyRange(new StringBuilder("buffer"), 1, 4));
            assertArrayEquals("uff".toCharArray(), ReaderApisExample.copyRange(CharBuffer.wrap("buffer"), 1, 4));
        }

        @Test
        void getCharsRejectsBadRange() {
            assertThrows(IndexOutOfBoundsException.class, () -> ReaderApisExample.copyRange(CharBuffer.wrap("abc"), 2, 5));
        }

        @Test
        void stdinEncodingIsDefined() {
            assertNotNull(ReaderApisExample.stdinEncoding());
        }
    }

    /** Math.powExact and the unsigned exact operations. */
    @Nested
    class ExactArithmetic {

        @Test
        void exactPower() {
            assertEquals(1024, ExactArithmeticExample.power(2, 10));
            assertEquals(1, ExactArithmeticExample.power(7, 0));
        }

        @Test
        void powerOverflowThrows() {
            assertThrows(ArithmeticException.class, () -> ExactArithmeticExample.power(2, 31));
        }

        @Test
        void negativeExponentThrows() {
            assertThrows(ArithmeticException.class, () -> ExactArithmeticExample.power(2, -1));
        }

        @Test
        void unsignedPowerUsesAll32Bits() {
            assertEquals("4294967295", Integer.toUnsignedString(ExactArithmeticExample.unsignedPower(-1, 1)));
            assertThrows(ArithmeticException.class, () -> ExactArithmeticExample.unsignedPower(2, 32));
        }

        @Test
        void unsignedMultiplyChecksOverflow() {
            assertEquals("4294901760", Integer.toUnsignedString(ExactArithmeticExample.unsignedMultiply(65536, 65535)));
            assertThrows(ArithmeticException.class, () -> ExactArithmeticExample.unsignedMultiply(65536, 65536));
        }

        @Test
        void attemptReportsTheExceptionName() {
            assertEquals("ArithmeticException", ExactArithmeticExample.attempt(() -> Math.powExact(10, 10)));
        }
    }

    /** Inflater and Deflater in try-with-resources. */
    @Nested
    class ZipApis {

        @Test
        void roundTrip() throws DataFormatException {
            byte[] data = "hello hello hello".getBytes(StandardCharsets.UTF_8);
            assertArrayEquals(data, InflaterDeflaterExample.decompress(InflaterDeflaterExample.compress(data)));
        }

        @Test
        void emptyInputRoundTrips() throws DataFormatException {
            assertArrayEquals(new byte[0], InflaterDeflaterExample.decompress(InflaterDeflaterExample.compress(new byte[0])));
        }

        @Test
        void garbageIsRejected() {
            assertThrows(DataFormatException.class, () -> InflaterDeflaterExample.decompress(new byte[] {1, 2, 3, 4}));
        }

        @Test
        void truncatedInputIsRejected() {
            byte[] whole = InflaterDeflaterExample.compress("hello hello hello hello".getBytes(StandardCharsets.UTF_8));
            byte[] half = java.util.Arrays.copyOf(whole, whole.length / 2);
            DataFormatException e = assertThrows(DataFormatException.class, () -> InflaterDeflaterExample.decompress(half));
            assertEquals("truncated input", e.getMessage());
        }

        @Test
        void closedDeflaterCannotCompress() {
            assertEquals("IllegalStateException", InflaterDeflaterExample.useAfterClose());
        }
    }

    /** ForkJoinPool as a ScheduledExecutorService and submitWithTimeout. */
    @Nested
    class ForkJoinScheduling {

        @Test
        void scheduledTaskRunsAfterTheDelay() throws Exception {
            long start = System.nanoTime();
            assertEquals("later", ForkJoinSchedulingExample.scheduleLater("later", 100));
            assertTrue(System.nanoTime() - start >= 90_000_000L, "ran too early");
        }

        @Test
        void fastTaskCompletesWithinTimeout() throws Exception {
            assertEquals("done", ForkJoinSchedulingExample.runWithTimeout(5, 5_000));
        }

        @Test
        void slowTaskIsCancelledByDefault() throws Exception {
            assertEquals("cancelled", ForkJoinSchedulingExample.runWithTimeout(5_000, 50));
        }

        @Test
        void failingTaskIsReportedAsFailedNotCancelled() throws Exception {
            // Thread.sleep refuses a negative time, so the task itself fails before the timeout.
            String result = ForkJoinSchedulingExample.runWithTimeout(-1, 5_000);
            assertTrue(result.startsWith("failed: java.lang.IllegalArgumentException"), result);
        }

        @Test
        void timeoutActionCanCompleteWithAFallback() throws Exception {
            assertEquals("cached value", ForkJoinSchedulingExample.runWithFallback(5_000, 50));
        }

        /** The code behind a completed task is interrupted too, it does not run to its end. */
        @Test
        void timeoutActionAlsoInterruptsTheRunningTask() throws Exception {
            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch interrupted = new CountDownLatch(1);
            try (ForkJoinPool pool = new ForkJoinPool(1)) {
                assertEquals("cached", pool.submitWithTimeout(() -> {
                    started.countDown();
                    try {
                        Thread.sleep(30_000);
                    } catch (InterruptedException e) {
                        interrupted.countDown();
                        throw e;
                    }
                    return "fresh";
                }, 50, TimeUnit.MILLISECONDS, task -> {
                    // On a busy machine the timeout can come first; a completed task never starts.
                    awaitQuietly(started);
                    task.complete("cached");
                }).get());
                assertTrue(interrupted.await(10, TimeUnit.SECONDS), "the sleeping task was interrupted");
            }
        }

        /** Closing a pool runs a delayed task that is still waiting, unless it is told to drop them. */
        @Test
        void closeRunsDelayedTasksUnlessTheyAreCancelled() {
            assertTrue(delayedTaskRunsAtClose(false, 200));
            assertFalse(delayedTaskRunsAtClose(true, 30_000)); // long, so that it cannot run before close()
        }

        private void awaitQuietly(CountDownLatch latch) {
            try {
                assertTrue(latch.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        private boolean delayedTaskRunsAtClose(boolean cancelDelayed, long delayMillis) {
            AtomicBoolean ran = new AtomicBoolean();
            try (ForkJoinPool pool = new ForkJoinPool(1)) {
                if (cancelDelayed) {
                    pool.cancelDelayedTasksOnShutdown();
                }
                pool.schedule(() -> ran.set(true), delayMillis, TimeUnit.MILLISECONDS);
            }
            return ran.get();
        }
    }

    /** SHAKE128-256 and SHAKE256-512. */
    @Nested
    class ShakeDigests {

        @Test
        void shake128OfAbcMatchesFips202() throws NoSuchAlgorithmException {
            assertEquals("5881092dd818bf5cf8a3ddb793fbcba74097d5c526a6d35f97b83351940f2cc8", ShakeDigestExample.hex("SHAKE128-256", "abc"));
        }

        @Test
        void shake128OfEmptyInput() throws NoSuchAlgorithmException {
            assertEquals("7f9c2ba4e88f827d616045507605853ed73b8093f6efbc88eb1a6eacfa66ef26", ShakeDigestExample.hex("SHAKE128-256", ""));
        }

        @Test
        void outputLengths() throws NoSuchAlgorithmException {
            assertEquals(32, ShakeDigestExample.length("SHAKE128-256"));
            assertEquals(64, ShakeDigestExample.length("SHAKE256-512"));
        }

        @Test
        void unsupportedOutputLengthIsUnknown() {
            assertThrows(NoSuchAlgorithmException.class, () -> ShakeDigestExample.length("SHAKE128-512"));
        }
    }
}
