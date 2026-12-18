package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java19.unicodeandconsole.StdoutEncodingProbe;
import com.tutorials.java19.unicodeandconsole.UnicodeAndConsole;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link UnicodeAndConsole}: Unicode 14 scripts and blocks, and stdout.encoding.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class UnicodeAndConsoleTest {

    @Test
    void vithkuqiIsAUnicode14Script() {
        assertEquals(Character.UnicodeScript.VITHKUQI, UnicodeAndConsole.scriptOf(UnicodeAndConsole.VITHKUQI_CAPITAL_A));
        assertEquals(Character.UnicodeBlock.VITHKUQI, UnicodeAndConsole.blockOf(UnicodeAndConsole.VITHKUQI_CAPITAL_A));
    }

    @Test
    void vithkuqiHasCaseMappings() {
        int lower = UnicodeAndConsole.toLowerCase(UnicodeAndConsole.VITHKUQI_CAPITAL_A);
        assertEquals(0x10597, lower);
        assertEquals(UnicodeAndConsole.VITHKUQI_CAPITAL_A, Character.toUpperCase(lower));
    }

    @Test
    void totoIsAUnicode14Script() {
        assertEquals(Character.UnicodeScript.TOTO, UnicodeAndConsole.scriptOf(UnicodeAndConsole.TOTO_LETTER_PA));
    }

    @Test
    void regexScriptClassMatchesOnlyVithkuqi() {
        assertTrue(UnicodeAndConsole.isAllVithkuqi(new String(Character.toChars(0x10570))));
        assertFalse(UnicodeAndConsole.isAllVithkuqi("A"));
    }

    @Test
    void stdoutEncodingNamesARealCharset() {
        String name = UnicodeAndConsole.stdoutEncoding();
        assertNotNull(name);
        assertNotNull(Charset.forName(name));
    }

    /** The probe prints the stdout.encoding property and the charset of the stream it writes to. */
    @Test
    void stdoutEncodingProbePrintsPropertyAndStreamCharset() {
        PrintStream original = System.out;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        System.setOut(new PrintStream(bytes, true, StandardCharsets.UTF_16BE));
        try {
            StdoutEncodingProbe.main(new String[0]);
        } finally {
            System.setOut(original);
        }
        assertEquals(System.getProperty("stdout.encoding") + " UTF-16BE" + System.lineSeparator(),
                bytes.toString(StandardCharsets.UTF_16BE));
    }
}
