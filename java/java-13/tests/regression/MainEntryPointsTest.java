package regression;

import static org.junit.jupiter.api.Assertions.assertFalse;

import com.tutorials.java13.bytebuffer.ByteBufferBulkExample;
import com.tutorials.java13.jvm.JvmFeaturesExample;
import com.tutorials.java13.reiwa.ReiwaEraExample;
import com.tutorials.java13.socket.LegacySocketExample;
import com.tutorials.java13.switchexpressions.SwitchYieldExample;
import com.tutorials.java13.textblockapi.TextBlockStringMethodsExample;
import com.tutorials.java13.textblocks.TextBlocksExample;
import com.tutorials.java13.xml.NamespaceAwareXmlExample;
import com.tutorials.java13.zipfs.ZipFileSystemExample;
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
    void byteBufferBulkExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("bytebuffer", console(ByteBufferBulkExample::main));
    }

    @Test
    void jvmFeaturesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("jvm", console(JvmFeaturesExample::main));
    }

    @Test
    void legacySocketExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("socket", console(LegacySocketExample::main));
    }

    @Test
    void namespaceAwareXmlExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("xml", console(NamespaceAwareXmlExample::main));
    }

    @Test
    void reiwaEraExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("reiwa", console(ReiwaEraExample::main));
    }

    @Test
    void switchYieldExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("switchyield", console(SwitchYieldExample::main));
    }

    @Test
    void textBlockStringMethodsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("textblockapi", console(TextBlockStringMethodsExample::main));
    }

    @Test
    void textBlocksExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("textblocks", console(TextBlocksExample::main));
    }

    @Test
    void zipFileSystemExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("zipfs", console(ZipFileSystemExample::main));
    }
}
