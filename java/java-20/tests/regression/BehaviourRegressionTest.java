package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.AccessFlag;
import java.lang.reflect.ClassFileFormatVersion;
import java.net.URI;
import java.net.URL;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Regression suite, part 2: named tests for behaviour Java 20 introduced or changed. Each test
 * name says what it guards, so a failure after a JDK or code change explains itself.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehaviourRegressionTest {

    /** Java 20 (JDK-8178355): IdentityHashMap.remove(key, value) compares the value with ==. */
    @Test
    void identityHashMapRemoveComparesValuesByIdentitySinceJava20() {
        Map<String, String> map = new IdentityHashMap<>();
        String key = "k";
        map.put(key, new String("v"));
        assertFalse(map.remove(key, "v"));
        assertEquals(1, map.size());
    }

    /** Same fix for replace(key, oldValue, newValue). */
    @Test
    void identityHashMapReplaceComparesValuesByIdentitySinceJava20() {
        Map<String, String> map = new IdentityHashMap<>();
        String key = "k";
        map.put(key, new String("v"));
        assertFalse(map.replace(key, "v", "w"));
    }

    /** Java 20: Thread.stop() throws instead of stopping the thread. */
    @Test
    @SuppressWarnings("removal")
    void threadStopThrowsUnsupportedOperationSinceJava20() {
        Thread notStarted = new Thread(() -> { });
        assertThrows(UnsupportedOperationException.class, notStarted::stop);
    }

    /** Java 20 deprecated every URL constructor (not for removal). */
    @Test
    void urlConstructorsAreDeprecatedSinceJava20() throws Exception {
        Deprecated deprecated = URL.class.getConstructor(String.class).getAnnotation(Deprecated.class);
        assertNotNull(deprecated);
        assertFalse(deprecated.forRemoval());
        assertEquals("20", deprecated.since());
    }

    /** URL.of(URI, null) must produce the same URL as URI.toURL(). */
    @Test
    void urlOfWithNullHandlerEqualsToUrl() throws Exception {
        URI uri = URI.create("https://example.org/a?b=c");
        assertEquals(uri.toURL().toExternalForm(), URL.of(uri, null).toExternalForm());
    }

    /** MatchResult snapshots keep group names (before Java 20 group(String) did not exist on them). */
    @Test
    void matchResultSnapshotKeepsGroupNames() {
        Matcher matcher = Pattern.compile("(?<word>\\w+)").matcher("hello world");
        matcher.find();
        MatchResult first = matcher.toMatchResult();
        matcher.find(); // moving the matcher must not change the snapshot
        assertEquals("hello", first.group("word"));
        assertEquals(Map.of("word", 1), first.namedGroups());
    }

    /** A group that exists but did not take part in the match is null by name too. */
    @Test
    void optionalNamedGroupThatDidNotMatchIsNull() {
        Matcher matcher = Pattern.compile("(?<a>x)?(?<b>y)").matcher("y");
        assertTrue(matcher.matches());
        MatchResult result = matcher.toMatchResult();
        assertNull(result.group("a"));
        assertEquals(-1, result.start("a"));
        assertEquals("y", result.group("b"));
    }

    /** Float.floatToFloat16 must round half to even (IEEE 754 default), not half up. */
    @Test
    void floatToFloat16RoundsHalfToEven() {
        assertEquals(2048f, Float.float16ToFloat(Float.floatToFloat16(2049f)));
    }

    /** Float16 NaN payloads stay NaN; -0.0 keeps its sign bit. */
    @Test
    void float16SpecialValuesArePreserved() {
        assertTrue(Float.isNaN(Float.float16ToFloat(Float.floatToFloat16(Float.NaN))));
        assertEquals((short) 0x8000, Float.floatToFloat16(-0.0f));
    }

    /** AccessFlag decoding depends on the location: the same bit is VOLATILE or BRIDGE. */
    @Test
    void accessFlagDecodingIsLocationSpecific() {
        assertEquals(java.util.Set.of(AccessFlag.VOLATILE), AccessFlag.maskToAccessFlags(0x0040, AccessFlag.Location.FIELD));
        assertEquals(java.util.Set.of(AccessFlag.BRIDGE), AccessFlag.maskToAccessFlags(0x0040, AccessFlag.Location.METHOD));
    }

    /** Class-file major numbers: 64 is Java 20, and they keep counting up by one per release. */
    @Test
    void classFileMajorVersionOfJava20Is64() {
        assertEquals(64, ClassFileFormatVersion.RELEASE_20.major());
        assertEquals(ClassFileFormatVersion.RELEASE_19.major() + 1, ClassFileFormatVersion.RELEASE_20.major());
    }

    /** Unicode 15.0: the Kawi script is known to Character and to regex. */
    @Test
    void unicode15KawiScriptIsKnown() {
        assertEquals(Character.UnicodeScript.KAWI, Character.UnicodeScript.forName("Kawi"));
        assertTrue(Pattern.matches("\\p{IsKawi}", new String(Character.toChars(0x11F04))));
    }
}
