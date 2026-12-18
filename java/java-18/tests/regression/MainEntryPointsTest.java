package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java18.corereflection.MethodHandleReflection;
import com.tutorials.java18.finalization.CleanerInsteadOfFinalize;
import com.tutorials.java18.inetaddressresolver.ResolverExample;
import com.tutorials.java18.inetaddressresolver.SystemLookupMain;
import com.tutorials.java18.javadocsnippets.JavadocSnippets;
import com.tutorials.java18.mathdivision.CeilingDivision;
import com.tutorials.java18.propertiesstore.ReproducibleProperties;
import com.tutorials.java18.simplewebserver.SimpleWebServerExample;
import com.tutorials.java18.smallapis.SmallApiAdditions;
import com.tutorials.java18.utf8default.CharsetReport;
import com.tutorials.java18.utf8default.Utf8ByDefault;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.UnsupportedEncodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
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
    void ceilingDivisionMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("mathdivision", console(CeilingDivision::main));
    }

    @Test
    void cleanerInsteadOfFinalizeMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("finalization", console(CleanerInsteadOfFinalize::main));
    }

    @Test
    void javadocSnippetsMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("javadocsnippets", console(JavadocSnippets::main));
    }

    @Test
    void methodHandleReflectionMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("corereflection", console(MethodHandleReflection::main));
    }

    @Test
    void reproduciblePropertiesMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("propertiesstore", console(ReproducibleProperties::main));
    }

    @Test
    void resolverExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("inetaddressresolver", console(ResolverExample::main));
    }

    @Test
    void simpleWebServerExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("simplewebserver", console(SimpleWebServerExample::main));
    }

    @Test
    void smallApiAdditionsMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("smallapis", console(SmallApiAdditions::main));
    }

    @Test
    void utf8ByDefaultMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("utf8default", console(Utf8ByDefault::main));
    }

    /** CharsetReport prints the default charset, native.encoding and file.encoding, one per line. */
    @Test
    void charsetReportMainPrintsTheThreeEncodings() throws Exception {
        assertEquals(Charset.defaultCharset().name() + "\n" + System.getProperty("native.encoding") + "\n"
                + System.getProperty("file.encoding") + "\n", console(CharsetReport::main));
    }

    /**
     * Without samples/inet-resolver on the class path the tutorial provider is not installed, so
     * the made-up names are unknown to the system resolver (the integration test runs the same
     * main with the provider and sees them resolve).
     */
    @Test
    void systemLookupMainWithoutTheProviderFindsNoTutorialNames() throws Exception {
        List<String> lines = console(SystemLookupMain::main).lines().toList();
        assertEquals(4, lines.size(), lines.toString());
        assertEquals("app.tutorial.test -> UnknownHostException", lines.get(0));
        assertEquals("db.tutorial.test -> UnknownHostException", lines.get(1));
        assertTrue(lines.get(2).startsWith("10.0.0.7 -> "), lines.get(2));
        assertEquals("missing.tutorial.test -> UnknownHostException", lines.get(3));
    }
}
