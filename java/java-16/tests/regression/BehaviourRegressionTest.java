package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java16.records.RecordsExample;
import com.tutorials.java16.records.RecordsExample.Point;
import java.lang.reflect.Field;
import java.lang.reflect.InaccessibleObjectException;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.JavaProcess;

/**
 * Regression suite, part 2: named tests that pin behaviour that Java 16 introduced or changed and
 * that is easy to break or misremember. Each test name says what it guards.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehaviourRegressionTest {

    /** Stream.toList(): unmodifiable but null-friendly; the two properties people mix up. */
    @Test
    void streamToListAllowsNullsButIsUnmodifiable() {
        List<String> list = Stream.of("a", null).toList();
        assertEquals(2, list.size());
        assertThrows(UnsupportedOperationException.class, () -> list.add("b"));
    }

    /** Collectors.toList() is still the place to go for a list you will modify. */
    @Test
    void collectorsToListStillReturnsAModifiableList() {
        List<String> list = Stream.of("a").collect(Collectors.toList());
        list.add("b");
        assertEquals(List.of("a", "b"), list);
    }

    /** JEP 396: deep reflection into java.lang is denied without --add-opens since Java 16. */
    @Test
    void deepReflectionIntoJavaLangDeniedByDefaultSinceJava16() throws NoSuchFieldException {
        Field value = String.class.getDeclaredField("value");
        assertThrows(InaccessibleObjectException.class, () -> value.setAccessible(true));
    }

    /**
     * Java 16 still honours --illegal-access=permit (with a deprecation warning); Java 17 ignores
     * it (JEP 403). The test pins whichever behaviour belongs to the running version.
     */
    @Test
    void illegalAccessPermitOnlyWorksUpToJava16() {
        JavaProcess.Result result = JavaProcess.runMain("com.tutorials.java16.encapsulation.EncapsulationExample",
                "--illegal-access=permit");
        assertEquals(0, result.exitCode, result.toString());
        if (Runtime.version().feature() == 16) {
            assertTrue(result.output.contains("String.value trySetAccessible()  = true"), result.output);
        } else {
            assertTrue(result.output.contains("Ignoring option --illegal-access"), result.output);
            assertTrue(result.output.contains("String.value trySetAccessible()  = false"), result.output);
        }
    }

    /** JEP 390: the wrapper constructors are deprecated FOR REMOVAL. */
    @Test
    @SuppressWarnings("removal")
    void integerConstructorDeprecatedForRemoval() throws NoSuchMethodException {
        Deprecated deprecated = Integer.class.getConstructor(int.class).getAnnotation(Deprecated.class);
        assertTrue(deprecated.forRemoval());
    }

    /** Records: deserialization goes through the canonical constructor (and its validation). */
    @Test
    void recordDeserializationRunsCompactConstructor() throws Exception {
        assertEquals("InvalidObjectException caused by IllegalArgumentException", RecordsExample.readTamperedPercentage());
    }

    /** Records: toString format that logs and tests depend on. */
    @Test
    void recordToStringFormat() {
        assertEquals("Point[x=1, y=-1]", new Point(1, -1).toString());
    }

    /** JEP 395: records cannot have setters; their fields are final even for reflection. */
    @Test
    void recordFieldsCannotBeChangedReflectively() throws Exception {
        Field x = Point.class.getDeclaredField("x");
        x.setAccessible(true); // our own class: allowed
        assertThrows(IllegalAccessException.class, () -> x.setInt(new Point(1, 2), 5));
    }

    /** Day period text "B" for the US locale in the middle of the morning. */
    @Test
    void dayPeriodLetterBInUsLocale() {
        assertEquals("10:00 in the morning", DateTimeFormatter.ofPattern("h:mm B", Locale.US).format(LocalTime.of(10, 0)));
    }

    /** mapMulti keeps encounter order of everything pushed, across elements. */
    @Test
    void mapMultiPreservesEncounterOrder() {
        List<Integer> result = Stream.of(1, 2).<Integer>mapMulti((n, sink) -> {
            sink.accept(n);
            sink.accept(n * 10);
        }).toList();
        assertEquals(List.of(1, 10, 2, 20), result);
    }

    /** Pattern variables: an unmatched null never throws. */
    @Test
    void instanceofPatternWithNullIsFalse() {
        Object nothing = null;
        List<String> seen = new ArrayList<>();
        if (nothing instanceof String s) {
            seen.add(s);
        }
        assertTrue(seen.isEmpty());
    }
}
