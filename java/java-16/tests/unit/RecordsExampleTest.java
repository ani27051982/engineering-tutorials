package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java16.records.RecordsExample;
import com.tutorials.java16.records.RecordsExample.Percentage;
import com.tutorials.java16.records.RecordsExample.Point;
import com.tutorials.java16.records.RecordsExample.Product;
import com.tutorials.java16.records.RecordsExample.User;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link RecordsExample}: generated members, extra constructors, compact
 * constructor validation and normalisation, interfaces, inner-class statics, local records,
 * reflection and serialization through the canonical constructor.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class RecordsExampleTest {

    @Test
    void generatedMembers() {
        Point p = new Point(1, 2);
        assertEquals(1, p.x());
        assertEquals(new Point(1, 2), p);
        assertEquals(new Point(1, 2).hashCode(), p.hashCode());
        assertEquals("Point[x=1, y=2]", p.toString());
        assertNotEquals(new Point(2, 1), p);
    }

    @Test
    void recordShape() {
        assertTrue(Point.class.isRecord());
        assertEquals(Record.class, Point.class.getSuperclass());
        assertTrue(Modifier.isFinal(Point.class.getModifiers()));
    }

    @Test
    void delegatingConstructorAndWither() {
        assertEquals(new Point(4, 4), new Point(4));
        assertEquals(new Point(0, 5), Point.ORIGIN.translate(0, 5));
    }

    @Test
    void compactConstructorNormalises() {
        User u = new User("  Bob@Mail.ORG", null);
        assertEquals("bob@mail.org", u.email());
        assertEquals("bob", u.display());
        assertEquals("Bobby", new User("bob@mail.org", "Bobby").display());
    }

    @Test
    void compactConstructorValidates() {
        assertThrows(NullPointerException.class, () -> new User(null, "x"));
        assertThrows(IllegalArgumentException.class, () -> new User("no-at-sign", "x"));
    }

    @Test
    void comparableAndCustomToString() {
        assertTrue(new Product("a", 1).compareTo(new Product("b", 1)) < 0);
        assertTrue(new Product("z", 1).compareTo(new Product("a", 2)) < 0);
        assertEquals("tea (3.05)", new Product("tea", 305).toString());
        assertEquals(new Product("tea", 1), new Product("tea", 1)); // equals still generated
    }

    @Test
    void staticMembersInInnerClass() {
        assertEquals("B-7: 0 pcs", RecordsExample.inventoryLine("B-7", 0));
    }

    @Test
    void localRecordGrouping() {
        assertEquals(Map.of('b', List.of("Bee", "bat")), RecordsExample.byInitial(List.of("bat", "Bee", "")));
    }

    @Test
    void reflectionOnComponents() {
        assertEquals(List.of("x:int", "y:int"), RecordsExample.components(Point.class));
        assertThrows(IllegalArgumentException.class, () -> RecordsExample.components(Object.class));
    }

    @Test
    void serializationRoundTrip() throws Exception {
        assertEquals(new Percentage(99), RecordsExample.roundTrip(new Percentage(99)));
    }

    @Test
    void deserializationCannotBypassValidation() throws Exception {
        assertEquals("InvalidObjectException caused by IllegalArgumentException", RecordsExample.readTamperedPercentage());
    }

    @Test
    void percentageBounds() {
        assertEquals(0, new Percentage(0).percent());
        assertThrows(IllegalArgumentException.class, () -> new Percentage(101));
        assertThrows(IllegalArgumentException.class, () -> new Percentage(-1));
    }
}
