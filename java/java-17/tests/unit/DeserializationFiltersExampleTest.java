package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.tutorials.java17.deserializationfilters.DeserializationFiltersExample;
import com.tutorials.java17.deserializationfilters.DeserializationFiltersExample.Note;
import com.tutorials.java17.deserializationfilters.FilterFactoryMain;
import com.tutorials.java17.deserializationfilters.RejectDateFilterFactory;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputFilter;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the deserialization filter helpers (JEP 415): the per-stream filters, the static
 * combinators added in Java 17 ({@code allowFilter}, {@code rejectFilter}, {@code merge},
 * {@code rejectUndecidedClass}) and the filter factory as a plain function.
 *
 * <p>The JVM-wide factory ({@code Config.setSerialFilterFactory}) can be set only once per JVM, so it
 * is tested in a child JVM by {@code integration.JvmFlagsIntegrationTest}, never here.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DeserializationFiltersExampleTest {

    /** Without a filter anything serializable is accepted, which is exactly the risk. */
    @Test
    void noFilterAcceptsEverything() {
        assertEquals("ok: Note", DeserializationFiltersExample.readWith(DeserializationFiltersExample.serialize(new Note("a")), null));
        assertEquals("ok: Date", DeserializationFiltersExample.readWith(DeserializationFiltersExample.serialize(new Date(1)), null));
    }

    /** The allow-list lets our own classes, String and primitive arrays through, nothing else. */
    @Test
    void allowListFilterRejectsForeignClasses() {
        ObjectInputFilter filter = DeserializationFiltersExample.allowListFilter();
        assertEquals("ok: String", DeserializationFiltersExample.readWith(DeserializationFiltersExample.serialize("text"), filter));
        assertEquals("ok: byte[]", DeserializationFiltersExample.readWith(DeserializationFiltersExample.serialize(new byte[2]), filter));
        // an array of objects is not a primitive array, even when its elements are Strings
        assertEquals("rejected", DeserializationFiltersExample.readWith(DeserializationFiltersExample.serialize(new String[] {"a"}), filter));
        assertEquals("rejected", DeserializationFiltersExample.readWith(DeserializationFiltersExample.serialize(new ArrayList<>(List.of(1))), filter));
    }

    /** The limits filter accepts an array at the limit and rejects one just above it. */
    @Test
    void limitsAreInclusive() {
        ObjectInputFilter limits = DeserializationFiltersExample.limits();
        assertEquals("ok: int[]", DeserializationFiltersExample.readWith(DeserializationFiltersExample.serialize(new int[1000]), limits));
        assertEquals("rejected", DeserializationFiltersExample.readWith(DeserializationFiltersExample.serialize(new int[1001]), limits));
    }

    /** combine() keeps both the allow-list and the requested limits, and rejects undecided classes. */
    @Test
    void combineMergesAndRejectsUndecided() {
        ObjectInputFilter combined = DeserializationFiltersExample.combine(null, DeserializationFiltersExample.limits());
        assertEquals("ok: Note", DeserializationFiltersExample.readWith(DeserializationFiltersExample.serialize(new Note("n")), combined));
        assertEquals("rejected", DeserializationFiltersExample.readWith(DeserializationFiltersExample.serialize(new Date(0)), combined));
        assertEquals("rejected", DeserializationFiltersExample.readWith(DeserializationFiltersExample.serialize(new int[2000]), combined));
        // With neither a current nor a requested filter only the allow-list remains.
        ObjectInputFilter onlyAllowList = DeserializationFiltersExample.combine(null, null);
        assertEquals("ok: int[]", DeserializationFiltersExample.readWith(DeserializationFiltersExample.serialize(new int[2000]), onlyAllowList));
    }

    /** A spying filter sees the class of every object read, including nested ones. */
    @Test
    void classesSeenIncludesNestedObjects() {
        assertEquals(List.of("Note"), DeserializationFiltersExample.classesSeen(DeserializationFiltersExample.serialize(new Note("x"))));
        // An ArrayList of Integers: the list, then Integer (and its superclass Number) when first met.
        List<String> seen = DeserializationFiltersExample.classesSeen(
                DeserializationFiltersExample.serialize(new ArrayList<>(List.of(1, 2))));
        assertEquals("ArrayList", seen.get(0));
        assertEquals(true, seen.contains("Integer"));
    }

    /** The factory is just a BinaryOperator: called with (current, requested) it returns the filter to use. */
    @Test
    void factoryAddsTheDateRuleToAnyFilter() {
        RejectDateFilterFactory factory = new RejectDateFilterFactory();
        ObjectInputFilter alone = factory.apply(null, null);
        assertEquals("rejected", DeserializationFiltersExample.readWith(DeserializationFiltersExample.serialize(new Date(0)), alone));
        assertEquals("ok: Note", DeserializationFiltersExample.readWith(DeserializationFiltersExample.serialize(new Note("n")), alone));
        ObjectInputFilter withLimits = factory.apply(null, DeserializationFiltersExample.limits());
        assertEquals("rejected", DeserializationFiltersExample.readWith(DeserializationFiltersExample.serialize(new int[5000]), withLimits));
    }

    /** In a JVM started without jdk.serialFilter there is no JVM-wide filter. */
    @Test
    void noJvmWideFilterByDefault() {
        assertNull(ObjectInputFilter.Config.getSerialFilter());
    }

    /**
     * Without the {@code api} argument the factory main installs nothing: it names the JVM's current
     * factory and reads a Note and a Date through it (safe to run in this JVM).
     */
    @Test
    void filterFactoryMainWithoutArgumentsOnlyReports() {
        PrintStream original = System.out;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        System.setOut(new PrintStream(bytes, true, StandardCharsets.UTF_8));
        try {
            FilterFactoryMain.main(new String[0]);
        } finally {
            System.setOut(original);
        }
        String expected = String.join(System.lineSeparator(),
                "factory: " + ObjectInputFilter.Config.getSerialFilterFactory().getClass().getSimpleName(),
                "Note -> " + DeserializationFiltersExample.readWith(DeserializationFiltersExample.serialize(new Note("n")), null),
                "Date -> " + DeserializationFiltersExample.readWith(DeserializationFiltersExample.serialize(new Date(0)), null),
                "");
        assertEquals(expected, bytes.toString(StandardCharsets.UTF_8));
    }

    /** A stream that sets its own filter must not lose the filter that was already in force. */
    @Test
    void settingAStreamFilterKeepsTheEarlierLimits() {
        byte[] bigArray = DeserializationFiltersExample.serialize(new int[5000]);
        ObjectInputFilter jvmWide = DeserializationFiltersExample.limits();
        ObjectInputFilter allowsAll = info -> ObjectInputFilter.Status.ALLOWED;

        assertEquals("rejected", DeserializationFiltersExample.readWith(bigArray,
                DeserializationFiltersExample.combine(jvmWide, allowsAll)));
        assertEquals("rejected", DeserializationFiltersExample.readWith(bigArray,
                new RejectDateFilterFactory().apply(jvmWide, allowsAll)));
    }
}
