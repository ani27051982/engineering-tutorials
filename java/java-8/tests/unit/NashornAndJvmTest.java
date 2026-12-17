package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.tutorials.java8.jvm.MetaspaceExample;
import com.tutorials.java8.nashorn.NashornExample;
import com.tutorials.java8.security.SecurityAdditionsExample;
import java.nio.charset.StandardCharsets;
import javax.script.ScriptException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the runtime-dependent lessons: Nashorn (only when the engine exists, which it
 * always does on JDK 8), Metaspace and the security additions.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class NashornAndJvmTest {

    @Test
    void nashornEvaluatesScripts() throws ScriptException {
        // Skipped (not failed) on a JDK without Nashorn, so the class stays honest on 15+.
        assumeTrue(NashornExample.isAvailable(), "Nashorn removed in Java 15");
        assertEquals(42, NashornExample.evalNumber("6 * 7"));
        assertEquals("Hello, DUKE from JavaScript", NashornExample.greetFromScript("duke"));
        assertEquals(42, ((Number) NashornExample.scriptFunction().apply(21)).intValue());
    }

    @Test
    void nashornReportsSyntaxErrors() {
        assumeTrue(NashornExample.isAvailable(), "Nashorn removed in Java 15");
        assertThrows(ScriptException.class, () -> NashornExample.evalNumber("6 *"));
    }

    @Test
    void metaspaceReplacedPermGen() {
        assertTrue(MetaspaceExample.hasMetaspace());
        assertFalse(MetaspaceExample.hasPermGen());
    }

    @Test
    void sha224KnownAnswer() throws Exception {
        // FIPS 180-4 test vector for "abc".
        assertEquals("23097d223405d8228642a477bda255b32aadbce4bda0b3f7e36c9da7", SecurityAdditionsExample.sha224Hex("abc"));
        assertEquals(56, SecurityAdditionsExample.sha224Hex("").length());
    }

    @Test
    void pbkdf2IsDeterministicForSameInputs() throws Exception {
        byte[] salt = "salt".getBytes(StandardCharsets.UTF_8);
        assertEquals(SecurityAdditionsExample.pbkdf2Prefix("pw".toCharArray(), salt, 10),
                SecurityAdditionsExample.pbkdf2Prefix("pw".toCharArray(), salt, 10));
        assertFalse(SecurityAdditionsExample.pbkdf2Prefix("pw".toCharArray(), salt, 10)
                .equals(SecurityAdditionsExample.pbkdf2Prefix("pw".toCharArray(), salt, 11)));
    }

    @Test
    void gcmRoundTripAndStrongRandom() throws Exception {
        assertEquals("hello", SecurityAdditionsExample.gcmRoundTrip("hello"));
        assertTrue(SecurityAdditionsExample.strongRandomAvailable());
    }
}
