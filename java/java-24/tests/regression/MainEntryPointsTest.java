package regression;

import static org.junit.jupiter.api.Assertions.assertFalse;

import com.tutorials.java24.aotcache.AotCacheExample;
import com.tutorials.java24.classfile.ClassFileApiExample;
import com.tutorials.java24.gatherers.GatherersExample;
import com.tutorials.java24.jvmfeatures.JvmFeaturesExample;
import com.tutorials.java24.nativeaccess.NativeAccessExample;
import com.tutorials.java24.newapis.NewApisExample;
import com.tutorials.java24.postquantum.PostQuantumCryptoExample;
import com.tutorials.java24.securitymanager.SecurityManagerExample;
import com.tutorials.java24.unsafewarnings.UnsafeMemoryAccessExample;
import com.tutorials.java24.virtualthreads.SynchronizedVirtualThreadsExample;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Every example's {@code main} prints exactly its walkthrough: the console output of
 * {@code main(new String[0])} is compared with the same golden file as the demo itself.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class MainEntryPointsTest {

    /** A {@code main} method, as a method reference. */
    private interface Main {
        void run(String[] args) throws Exception;
    }

    /** Runs {@code main} with no arguments and returns everything it printed on System.out. */
    private static String console(Main main) throws Exception {
        PrintStream original = System.out;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream capture;
        try {
            capture = new PrintStream(bytes, true, "UTF-8");
        } catch (UnsupportedEncodingException impossible) {
            throw new IllegalStateException(impossible);
        }
        System.setOut(capture);
        try {
            main.run(new String[0]);
        } finally {
            System.setOut(original);
            capture.close();
        }
        String printed = new String(bytes.toByteArray(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertFalse(printed.isEmpty(), "main printed nothing");
        return printed;
    }

    @Test
    void classFileApiExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("classfile", console(ClassFileApiExample::main));
    }

    @Test
    void gatherersExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("gatherers", console(GatherersExample::main));
    }

    @Test
    void jvmFeaturesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("jvmfeatures", console(JvmFeaturesExample::main));
    }

    @Test
    void newApisExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("newapis", console(NewApisExample::main));
    }

    @Test
    void postQuantumCryptoExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("postquantum", console(PostQuantumCryptoExample::main));
    }

    @Test
    void securityManagerExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("securitymanager", console(SecurityManagerExample::main));
    }

    @Test
    void nativeAccessExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("nativeaccess", console(NativeAccessExample::main));
    }

    @Test
    void unsafeMemoryAccessExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("unsafewarnings", console(UnsafeMemoryAccessExample::main));
    }

    @Test
    void synchronizedVirtualThreadsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("virtualthreads", console(SynchronizedVirtualThreadsExample::main));
    }

    @Test
    void aotCacheExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("aotcache", console(AotCacheExample::main));
    }
}
