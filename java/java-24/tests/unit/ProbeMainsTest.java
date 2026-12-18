package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java24.aotcache.AotCacheExample;
import com.tutorials.java24.nativeaccess.NativeAccessExample;
import com.tutorials.java24.unsafewarnings.UnsafeMemoryAccessExample;
import com.tutorials.java24.virtualthreads.SynchronizedVirtualThreadsExample;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The small programs that the integration tests start in child JVMs (with special flags), run here
 * in this JVM with its default settings, where each prints its normal result.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ProbeMainsTest {

    /** A {@code main} method, as a method reference. */
    private interface Main {
        void run(String[] args) throws Exception;
    }

    private static String console(Main main) throws Exception {
        PrintStream original = System.out;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        System.setOut(new PrintStream(bytes, true, StandardCharsets.UTF_8));
        try {
            main.run(new String[0]);
        } finally {
            System.setOut(original);
        }
        return bytes.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    /** The training app of the AOT cache lesson sums 2 + 4 + ... + 200. */
    @Test
    void aotTrainingAppPrintsItsSum() throws Exception {
        assertEquals("sum=10100\n", console(AotCacheExample.TrainingApp::main));
    }

    /**
     * Without --enable-native-access the default (warn) still lets loadLibrary run, so a missing
     * library ends in UnsatisfiedLinkError rather than IllegalCallerException.
     */
    @Test
    void libraryLoaderReachesTheLibraryLookup() throws Exception {
        String expected = "nativeAccessEnabled="
                + NativeAccessExample.LibraryLoader.class.getModule().isNativeAccessEnabled() + "\nUnsatisfiedLinkError\n";
        assertEquals(expected, console(NativeAccessExample.LibraryLoader::main));
    }

    /** With the Java 24 default (warn) the Unsafe memory calls still work. */
    @Test
    void legacyUnsafeUserReadsBackWhatItWrote() throws Exception {
        assertEquals("read back 42\n", console(UnsafeMemoryAccessExample.LegacyUnsafeUser::main));
    }

    /** The probe prints how long the sleeping tasks took, which is at least one sleep. */
    @Test
    void virtualThreadProbePrintsElapsedMillis() throws Exception {
        String out = console(SynchronizedVirtualThreadsExample.Probe::main);
        assertTrue(out.matches("elapsedMillis=\\d+\n"), out);
        long millis = Long.parseLong(out.strip().substring("elapsedMillis=".length()));
        assertTrue(millis >= SynchronizedVirtualThreadsExample.SLEEP_MILLIS, out);
    }
}
