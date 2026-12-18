package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java23.unsafedeprecation.UnsafeDeprecationExample;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link UnsafeDeprecationExample}: the deprecation markers of JEP 471 and the
 * supported replacements (VarHandle on-heap, FFM off-heap).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class UnsafeDeprecationExampleTest {

    /** The on-heap accessors are deprecated for removal since 23. */
    @Test
    void getIntIsDeprecatedForRemoval() throws Exception {
        assertEquals("getInt: forRemoval=true since=23",
                UnsafeDeprecationExample.deprecationOf("getInt", Object.class, long.class));
    }

    /** So are the off-heap ones, such as allocateMemory. */
    @Test
    void allocateMemoryIsDeprecatedForRemoval() throws Exception {
        assertEquals("allocateMemory: forRemoval=true since=23",
                UnsafeDeprecationExample.deprecationOf("allocateMemory", long.class));
    }

    /** Error path: asking for a method Unsafe does not have is a NoSuchMethodException. */
    @Test
    void unknownMethodIsReported() {
        assertThrows(NoSuchMethodException.class, () -> UnsafeDeprecationExample.deprecationOf("noSuchMethod"));
    }

    /** VarHandle.getAndAdd is atomic: no increments are lost across threads. */
    @Test
    void varHandleIncrementsAreAtomic() throws Exception {
        assertEquals(8 * 500, UnsafeDeprecationExample.atomicIncrements(8, 500));
        assertEquals(0, UnsafeDeprecationExample.atomicIncrements(3, 0));
    }

    /** Array CAS: the first swap succeeds, the second sees a changed value and fails. */
    @Test
    void arrayCompareAndSetSwapsOnce() {
        assertEquals("[1, 99, 3] swapped=true second=false", UnsafeDeprecationExample.arrayCompareAndSet());
    }

    /** FFM off-heap memory: sums correctly, and an empty input allocates nothing and sums to 0. */
    @Test
    void offHeapSum() {
        assertEquals(60, UnsafeDeprecationExample.offHeapSum(10, 20, 30));
        assertEquals(0, UnsafeDeprecationExample.offHeapSum());
        assertEquals(-1, UnsafeDeprecationExample.offHeapSum(Long.MAX_VALUE, Long.MIN_VALUE));
    }

    /** The four values the new launcher option accepts, in order of strictness. */
    @Test
    void launcherOptionValues() {
        assertEquals(4, UnsafeDeprecationExample.launcherOptionValues().size());
        assertEquals("deny", UnsafeDeprecationExample.launcherOptionValues().get(3));
    }

    /** In Java 23 the memory-access methods are still allowed by default: the real calls work. */
    @Test
    void unsafeMemoryAccessIsAllowedByDefault() throws Exception {
        assertEquals("allocateMemory/putLong/getLong/freeMemory ok: 42", UnsafeDeprecationExample.callUnsafeMemoryAccess());
    }

    /** {@code main --probe} prints the outcome of those calls. */
    @Test
    void probePrintsTheOutcome() {
        PrintStream original = System.out;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        System.setOut(new PrintStream(bytes, true, StandardCharsets.UTF_8));
        try {
            UnsafeDeprecationExample.main(new String[] {"--probe"});
        } finally {
            System.setOut(original);
        }
        assertEquals("allocateMemory/putLong/getLong/freeMemory ok: 42" + System.lineSeparator(),
                bytes.toString(StandardCharsets.UTF_8));
    }
}
