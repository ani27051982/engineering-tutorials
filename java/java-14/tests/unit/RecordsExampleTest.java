package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java14.records.RecordsExample;
import com.tutorials.java14.records.RecordsExample.Basket;
import com.tutorials.java14.records.RecordsExample.Employee;
import com.tutorials.java14.records.RecordsExample.Point;
import com.tutorials.java14.records.RecordsExample.Range;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.InMemoryCompiler;

/**
 * Unit tests for records (PREVIEW, JEP 359): generated members, compact constructors, and the
 * rules the compiler enforces (checked by compiling snippets with this release's preview flags).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class RecordsExampleTest {

    /** javac options for snippets that use this release's preview features. */
    static final String[] PREVIEW = {"--enable-preview", "--release", "14"};

    /** Accessors, equals, hashCode and toString are generated from the components. */
    @Test
    void generatedMembers() {
        Point p = new Point(1, 2);
        assertEquals(1, p.x());
        assertEquals(new Point(1, 2), p);
        assertNotEquals(new Point(2, 1), p);
        assertEquals(new Point(1, 2).hashCode(), p.hashCode());
        assertEquals("Point[x=1, y=2]", p.toString());
    }

    /** Records are final and their component fields are private final. */
    @Test
    void recordsAreFinalWithFinalFields() throws Exception {
        assertTrue(Modifier.isFinal(Point.class.getModifiers()));
        int modifiers = Point.class.getDeclaredField("x").getModifiers();
        assertTrue(Modifier.isPrivate(modifiers) && Modifier.isFinal(modifiers));
    }

    /** The compact constructor validates; equal bounds are fine. */
    @Test
    void compactConstructorValidates() {
        assertEquals(1, new Range(3, 3).length());
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> new Range(4, 3));
        assertEquals("(4,3)", e.getMessage());
    }

    /** The compact constructor's defensive copy keeps the record immutable. */
    @Test
    void defensiveCopy() {
        List<String> items = new ArrayList<>(List.of("a"));
        Basket basket = new Basket("Ada", items);
        items.add("b");
        assertEquals(List.of("a"), basket.items());
        assertThrows(UnsupportedOperationException.class, () -> basket.items().add("c"));
        assertThrows(NullPointerException.class, () -> new Basket("Ada", java.util.Arrays.asList("a", null)));
    }

    /** A record can implement Comparable. */
    @Test
    void comparable() {
        List<Employee> staff = new ArrayList<>(List.of(new Employee("Zed", 10), new Employee("Amy", 10), new Employee("Bo", 5)));
        staff.sort(null);
        assertEquals(List.of(new Employee("Bo", 5), new Employee("Amy", 10), new Employee("Zed", 10)), staff);
    }

    /** Local records: sorted by headcount, then name. */
    @Test
    void localRecords() {
        assertEquals(List.of("Headcount[department=b, people=2]", "Headcount[department=a, people=1]"),
                RecordsExample.headcounts(Map.of("a", List.of("x"), "b", List.of("y", "z"))));
        assertEquals(List.of(), RecordsExample.headcounts(Map.of()));
    }

    /** Reflection sees the components in declaration order. */
    @Test
    void reflection() {
        assertTrue(RecordsExample.isRecord(Range.class));
        assertFalse(RecordsExample.isRecord(Object.class));
        assertEquals(List.of("owner:String", "items:List"), RecordsExample.components(Basket.class));
        assertEquals(List.of(), RecordsExample.components(String.class));
    }

    /** A record cannot extend another class. */
    @Test
    void recordCannotExtend() {
        String source = "public class Snippet { static class Base {} record R(int a) extends Base {} }";
        assertFalse(InMemoryCompiler.errors("Snippet", source, PREVIEW).isEmpty());
    }

    /** A record cannot declare extra instance fields (static ones are fine). */
    @Test
    void recordCannotDeclareInstanceFields() {
        String bad = "public class Snippet { record R(int a) { int cache; } }";
        String good = "public class Snippet { record R(int a) { static int counter; } }";
        assertFalse(InMemoryCompiler.errors("Snippet", bad, PREVIEW).isEmpty());
        assertTrue(InMemoryCompiler.errors("Snippet", good, PREVIEW).isEmpty());
    }

    /** Without --enable-preview, javac 14 refuses records. */
    @Test
    void recordsNeedThePreviewFlag() {
        String source = "public class Snippet { record R(int a) {} }";
        assertFalse(InMemoryCompiler.errors("Snippet", source, "--release", "14").isEmpty());
    }
}
