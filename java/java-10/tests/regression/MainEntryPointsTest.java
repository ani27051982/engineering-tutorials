package regression;

import static org.junit.jupiter.api.Assertions.assertFalse;

import com.tutorials.java10.apiadditions.ManagementAndLockAdditionsExample;
import com.tutorials.java10.io.CharsetIoAdditionsExample;
import com.tutorials.java10.jvm.ContainerAwarenessExample;
import com.tutorials.java10.localeextensions.UnicodeLocaleExtensionsExample;
import com.tutorials.java10.localvariabletypeinference.VarExample;
import com.tutorials.java10.localvariabletypeinference.VarNonDenotableTypesExample;
import com.tutorials.java10.optional.OptionalOrElseThrowExample;
import com.tutorials.java10.unmodifiablecopies.UnmodifiableCopiesExample;
import com.tutorials.java10.versioning.TimeBasedVersionExample;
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
    void charsetIoAdditionsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("charset-io-additions", console(CharsetIoAdditionsExample::main));
    }

    @Test
    void containerAwarenessExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("container-awareness", console(ContainerAwarenessExample::main));
    }

    @Test
    void managementAndLockAdditionsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("management-and-lock-additions", console(ManagementAndLockAdditionsExample::main));
    }

    @Test
    void optionalOrElseThrowExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("optional-or-else-throw", console(OptionalOrElseThrowExample::main));
    }

    @Test
    void timeBasedVersionExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("time-based-version", console(TimeBasedVersionExample::main));
    }

    @Test
    void unicodeLocaleExtensionsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("unicode-locale-extensions", console(UnicodeLocaleExtensionsExample::main));
    }

    @Test
    void unmodifiableCopiesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("unmodifiable-copies", console(UnmodifiableCopiesExample::main));
    }

    @Test
    void varExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("var", console(VarExample::main));
    }

    @Test
    void varNonDenotableTypesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("var-non-denotable-types", console(VarNonDenotableTypesExample::main));
    }
}
