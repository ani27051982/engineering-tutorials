package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java10.localvariabletypeinference.VarExample;
import java.io.ByteArrayOutputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Regression suite, part 2: named tests that pin Java 10 behaviour which is easy to break or to
 * misremember. Each name reads like the rule it guards.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehaviourRegressionTest {

    @Test
    void varInfersPrimitiveIntNotInteger() {
        var x = 1;
        Object boxed = x; // boxing happens only here, on assignment to Object
        assertEquals(Integer.class, boxed.getClass());
        assertEquals("Integer", VarExample.literalTypes().get(0));
    }

    @Test
    void varBytePlusByteIsInt() {
        assertEquals("Integer", VarExample.literalTypes().get(6));
    }

    @Test
    void listCopyOfRejectsNullElements() {
        assertThrows(NullPointerException.class, () -> List.copyOf(Arrays.asList("a", null)));
    }

    @Test
    void listCopyOfOfMutableListMakesANewList() {
        var mutable = new ArrayList<>(List.of(1));
        assertNotSame(mutable, List.copyOf(mutable));
    }

    @Test
    void setCopyOfDropsDuplicatesWhileSetOfThrows() {
        assertEquals(1, Set.copyOf(List.of("a", "a")).size());
        assertThrows(IllegalArgumentException.class, () -> Set.of("a", "a"));
    }

    @Test
    void unmodifiableViewIsNotACopy() {
        var source = new ArrayList<>(List.of("a"));
        var view = Collections.unmodifiableList(source);
        source.add("b");
        assertEquals(2, view.size());
    }

    @Test
    void toUnmodifiableListRejectsNulls() {
        assertThrows(NullPointerException.class, () -> Stream.of((String) null).collect(Collectors.toUnmodifiableList()));
    }

    @Test
    void toUnmodifiableMapThrowsOnDuplicateKeyWithoutMergeFunction() {
        assertThrows(IllegalStateException.class,
                () -> Stream.of("x", "y").collect(Collectors.toUnmodifiableMap(String::length, s -> s)));
    }

    @Test
    void optionalOrElseThrowMessageIsNoValuePresent() {
        var e = assertThrows(java.util.NoSuchElementException.class, () -> Optional.empty().orElseThrow());
        assertEquals("No value present", e.getMessage());
    }

    @Test
    void readerTransferToReturnsCharCountNotByteCount() throws Exception {
        assertEquals(3, new StringReader("äöü").transferTo(new StringWriter())); // 6 bytes in UTF-8
    }

    @Test
    void byteArrayOutputStreamToStringCharsetDecodesUtf8() {
        var bytes = new ByteArrayOutputStream();
        byte[] euro = "\u20ac".getBytes(StandardCharsets.UTF_8);
        bytes.write(euro, 0, euro.length);
        assertEquals("\u20ac", bytes.toString(StandardCharsets.UTF_8));
    }

    @Test
    void currencyExtensionChangesCurrencyNotLanguage() {
        var locale = Locale.forLanguageTag("en-US-u-cu-eur");
        assertEquals("en", locale.getLanguage());
        assertEquals("eur", locale.getUnicodeLocaleType("cu"));
    }

    @Test
    void runtimeVersionFeatureEqualsDeprecatedMajor() {
        @SuppressWarnings("deprecation")
        int major = Runtime.version().major();
        assertEquals(Runtime.version().feature(), major);
    }

    @Test
    void featureVersionOfThisModuleIsAtLeast10() {
        assertTrue(Runtime.version().feature() >= 10);
    }

    @Test
    void mapCopyOfIsImmutable() {
        var copy = Map.copyOf(Map.of("k", 1));
        assertThrows(UnsupportedOperationException.class, () -> copy.put("j", 2));
    }
}
