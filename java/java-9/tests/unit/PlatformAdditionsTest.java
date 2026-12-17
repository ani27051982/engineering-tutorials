package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java9.jshell.JShellApiExample;
import com.tutorials.java9.jvm.StringConcatExample;
import com.tutorials.java9.resourcebundles.Utf8ResourceBundleExample;
import com.tutorials.java9.security.SecurityAdditionsExample;
import com.tutorials.java9.serialfilter.SerializationFilterExample;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import jdk.jshell.SourceCodeAnalysis;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for platform-level Java 9 features that still have an API: the JShell API
 * (JEP 222), UTF-8 property bundles (JEP 226), SHA-3 and DRBG (JEPs 202, 273), PKCS12 as the
 * default keystore (JEP 229), serialization filters (JEP 290) and the invisible compact
 * strings / indified string concatenation (JEPs 254, 280).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PlatformAdditionsTest {

    @Test
    void jshellEvaluatesSnippetsInOneSession() {
        List<String> lines = JShellApiExample.evaluate("int a = 2;", "a * 21");
        assertEquals(List.of("int a = 2; => 2 [VALID]", "a * 21 => 42 [VALID]"), lines);
    }

    @Test
    void jshellRejectsUnknownNamesAndKeepsGoingAfterExceptions() {
        List<String> lines = JShellApiExample.evaluate("undefinedName + 1", "Integer.parseInt(\"x\")", "1 + 1");
        assertTrue(lines.get(0).endsWith("[REJECTED]"), lines.toString());
        assertTrue(lines.get(1).contains("threw EvalException"), lines.toString());
        assertEquals("1 + 1 => 2 [VALID]", lines.get(2));
    }

    @Test
    void jshellCompletenessAndVars() {
        assertEquals(SourceCodeAnalysis.Completeness.DEFINITELY_INCOMPLETE, JShellApiExample.completeness("int y = "));
        assertEquals(SourceCodeAnalysis.Completeness.COMPLETE, JShellApiExample.completeness("int y = 1;"));
        assertEquals(List.of("int width = 6", "int height = 7", "String label = \"area\""), JShellApiExample.vars());
    }

    @Test
    void propertiesBundlesAreReadAsUtf8() {
        assertEquals("Gr\u00fc\u00df Gott", Utf8ResourceBundleExample.message(Locale.GERMAN, "greeting"));
        assertEquals("\u3053\u3093\u306b\u3061\u306f", Utf8ResourceBundleExample.message(Locale.JAPANESE, "greeting"));
        assertEquals("Hello", Utf8ResourceBundleExample.message(Locale.FRENCH, "greeting"));
        assertTrue(Utf8ResourceBundleExample.codePoints(Locale.GERMAN, "greeting").startsWith("U+0047 U+0072 U+00FC"));
    }

    @Test
    void sha3KnownAnswers() throws Exception {
        assertEquals("3a985da74fe225b2045c172d6bd390bd855f086e3e9d525b46bfe24511431532",
                SecurityAdditionsExample.hex("SHA3-256", "abc"));
        assertEquals("pkcs12", SecurityAdditionsExample.defaultKeystoreType());
        assertTrue(SecurityAdditionsExample.drbg().startsWith("algorithm=DRBG"));
    }

    @Test
    void serializationFilterAllowsAndRejects() {
        byte[] order = SerializationFilterExample.serialize(new SerializationFilterExample.Order("pen"));
        byte[] gadget = SerializationFilterExample.serialize(new SerializationFilterExample.Gadget());
        assertEquals("accepted Order", SerializationFilterExample.deserialize(order, SerializationFilterExample.ALLOW_LIST));
        assertEquals("rejected (InvalidClassException)",
                SerializationFilterExample.deserialize(gadget, SerializationFilterExample.ALLOW_LIST));
        assertEquals("rejected (InvalidClassException)",
                SerializationFilterExample.deserialize(SerializationFilterExample.serialize(new int[10]), "maxarray=5"));
        List<String> log = new ArrayList<>();
        assertEquals("accepted Order", SerializationFilterExample.deserializeWithLoggingFilter(order, log));
        assertEquals(List.of("check Order depth=1"), log);
    }

    @Test
    void stringConcatAndCompactStringsAreInvisibleToCode() {
        assertEquals("item pen x3!", StringConcatExample.label("pen", 3));
        assertEquals("item null x0!", StringConcatExample.label(null, 0));
        assertEquals("latin length=11, mixed length=13, mixed ends with euro: true",
                StringConcatExample.compactStringsAreInvisible());
    }
}
