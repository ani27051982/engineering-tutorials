package regression;

import static org.junit.jupiter.api.Assertions.assertFalse;

import com.tutorials.java26.aotcache.AotCacheAnyGcExample;
import com.tutorials.java26.finalfields.FinalFieldMutationExample;
import com.tutorials.java26.hpke.HpkeExample;
import com.tutorials.java26.http3.Http3ClientExample;
import com.tutorials.java26.newapis.NewApisExample;
import com.tutorials.java26.removals.RemovalsExample;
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
    void hpkeExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("hpke", console(HpkeExample::main));
    }

    @Test
    void http3ClientExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("http3", console(Http3ClientExample::main));
    }

    @Test
    void newApisExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("newapis", console(NewApisExample::main));
    }

    @Test
    void removalsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("removals", console(RemovalsExample::main));
    }

    @Test
    void finalFieldMutationExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("finalfields", console(FinalFieldMutationExample::main));
    }

    @Test
    void aotCacheAnyGcExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("aotcache", console(AotCacheAnyGcExample::main));
    }
}
