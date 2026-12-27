package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java15.eddsa.EdDsaExample;
import com.tutorials.java15.helpfulnpe.HelpfulNpeExample;
import com.tutorials.java15.hiddenclasses.HiddenClassesExample;
import com.tutorials.java15.records.RecordsExample.Point;
import com.tutorials.java15.stringapi.StringApiExample;
import com.tutorials.java15.textblocks.TextBlocksExample;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Regression suite, part 2: named tests that pin behaviour that is easy to break by accident or
 * that Java 15 changed. Each test name says what it guards.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehaviourRegressionTest {

    /** A text block in a file saved with Windows line endings still yields \n only. */
    @Test
    void textBlockNormalisesCrLfToLf(@TempDir Path dir) throws Exception {
        String source = "public class Crlf {\r\n"
                + "    public static String value() {\r\n"
                + "        return \"\"\"\r\n"
                + "            a\r\n"
                + "            b\r\n"
                + "            \"\"\";\r\n"
                + "    }\r\n"
                + "}\r\n";
        Path file = dir.resolve("Crlf.java");
        Files.write(file, source.getBytes(StandardCharsets.UTF_8));
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        // Text blocks are standard since 15, so no preview flag is needed for this source.
        assertEquals(0, javac.run(null, null, null, "-d", dir.toString(), file.toString()));
        try (URLClassLoader loader = new URLClassLoader(new URL[]{dir.toUri().toURL()}, null)) {
            Method value = loader.loadClass("Crlf").getMethod("value");
            assertEquals("a\nb\n", value.invoke(null));
        }
    }

    /** Content lines never keep the incidental indentation of the surrounding code. */
    @Test
    void textBlockStripsIncidentalIndentation() {
        assertFalse(TextBlocksExample.jsonOrder().startsWith(" "));
    }

    /** translateEscapes must not start translating unicode escapes. */
    @Test
    void translateEscapesRejectsUnicodeEscape() {
        assertThrows(IllegalArgumentException.class, () -> "\\u0041".translateEscapes());
    }

    /** Math.abs keeps its old overflow; only absExact throws. */
    @Test
    void mathAbsOfMinValueIsStillNegative() {
        assertEquals(Integer.MIN_VALUE, Math.abs(Integer.MIN_VALUE));
        assertThrows(ArithmeticException.class, () -> Math.absExact(Integer.MIN_VALUE));
    }

    /** JDK-8233014: helpful NPE messages are on by default since 15. */
    @Test
    void helpfulNpeMessagesOnByDefaultSinceJava15() {
        assertEquals("Cannot load from int array because \"values\" is null",
                HelpfulNpeExample.messageOf(() -> HelpfulNpeExample.firstOf(null)));
    }

    /** EdDSA keeps matching the RFC 8032 known-answer test. */
    @Test
    void edDsaMatchesRfc8032KnownAnswer() throws Exception {
        assertEquals(EdDsaExample.RFC_SIGNATURE, EdDsaExample.toHex(
                EdDsaExample.sign(EdDsaExample.privateKeyFromRaw(EdDsaExample.RFC_SECRET_KEY), new byte[0])));
    }

    /** A hidden class must stay invisible to Class.forName. */
    @Test
    void hiddenClassNotFoundByName() throws Exception {
        Class<?> hidden = HiddenClassesExample.defineHidden(HiddenClassesExample.templateBytes());
        assertThrows(ClassNotFoundException.class, () -> Class.forName(hidden.getName()));
    }

    /** Record toString format is specified loosely but is stable; logs and tests depend on it. */
    @Test
    void recordToStringFormat() {
        assertEquals("Point[x=-1, y=0]", new Point(-1, 0).toString());
        assertNotEquals(new Point(0, 1), new Point(1, 0));
    }

    /** JEP 372: no JavaScript engine ships with the JDK any more. */
    @Test
    void nashornRemovedSinceJava15() {
        assertTrue(new javax.script.ScriptEngineManager().getEngineFactories().stream()
                .noneMatch(f -> f.getNames().contains("nashorn")));
    }

    /** JEP 385: RMI Activation is deprecated for removal in 15 (and removed in 17). */
    @Test
    void rmiActivationDeprecatedForRemoval() {
        try {
            Class<?> activatable = Class.forName("java.rmi.activation.Activatable");
            Deprecated deprecated = activatable.getAnnotation(Deprecated.class);
            assertTrue(deprecated != null && deprecated.forRemoval(), "expected @Deprecated(forRemoval=true)");
            assertEquals("15", deprecated.since());
        } catch (ClassNotFoundException removed) {
            // Running this module on JDK 17+ (removed by JEP 407) is the only acceptable reason.
            assertTrue(Runtime.version().feature() >= 17, "Activatable missing on " + Runtime.version());
        }
    }

    /** Where the closing delimiter sits decides whether the value ends with a newline. */
    @Test
    void textBlockClosingDelimiterControlsTrailingNewline() {
        assertTrue(TextBlocksExample.jsonOrder().endsWith("}\n"));
        assertTrue(TextBlocksExample.noTrailingNewline().endsWith("two"));
    }

    /** Records with equal components are interchangeable in collections. */
    @Test
    void recordsInListsCompareByValue() {
        assertEquals(List.of(new Point(1, 1)), List.of(Point.diagonal(1)));
    }

    /** {@code %d} prints the digits of the default locale; the lesson's templates must not depend on it. */
    @Test
    void templatesPrintTheSameDigitsUnderAnArabicDefaultLocale() {
        Locale before = Locale.getDefault();
        Locale.setDefault(Locale.forLanguageTag("ar-EG"));
        try {
            assertNotEquals("3", "%d".formatted(3), "ar-EG prints Arabic-Indic digits");
            assertEquals("book     x  3", StringApiExample.orderLine("book", 3));
            assertTrue(TextBlocksExample.sqlQuery("users", 5).endsWith("LIMIT 5"),
                    TextBlocksExample.sqlQuery("users", 5));
        } finally {
            Locale.setDefault(before);
        }
    }
}
