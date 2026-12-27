package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.hibernate7.model.Address;
import com.tutorials.hibernate7.model.KeywordsConverter;
import com.tutorials.hibernate7.model.Publisher;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the value semantics of the small model classes, without a database: the
 * {@code @Embeddable} {@link Address} compares by value, a {@code Tag} by its natural key (its
 * name), and a {@link Publisher} keeps its embedded address.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ModelValuesTest {

    /** Embeddables have no identity of their own: equal fields, equal objects. */
    @Test
    void addressIsAValueObject() {
        Address a = new Address("1 Main St", "Springfield", "US");
        Address same = new Address("1 Main St", "Springfield", "US");
        assertEquals("1 Main St", a.getStreet());
        assertEquals("Springfield", a.getCity());
        assertEquals("US", a.getCountry());
        assertEquals(a, a);
        assertEquals(a, same);
        assertEquals(a.hashCode(), same.hashCode());
        assertNotEquals(a, new Address("2 Main St", "Springfield", "US"));
        assertNotEquals(a, new Address("1 Main St", "Shelbyville", "US"));
        assertNotEquals(a, new Address("1 Main St", "Springfield", "CA"));
        assertNotEquals(a, "1 Main St, Springfield, US");
        assertEquals("1 Main St, Springfield, US", a.toString());
    }

    /** A tag's equality is its name, so it works in a HashSet before it has an id. */
    @Test
    void tagComparesByName() {
        com.tutorials.hibernate7.model.Tag java = new com.tutorials.hibernate7.model.Tag("java");
        assertNull(java.getId());
        assertEquals("java", java.getName());
        assertTrue(java.getBooks().isEmpty());
        assertEquals(java, java);
        assertEquals(java, new com.tutorials.hibernate7.model.Tag("java"));
        assertEquals(java.hashCode(), new com.tutorials.hibernate7.model.Tag("java").hashCode());
        assertNotEquals(java, new com.tutorials.hibernate7.model.Tag("sql"));
        assertNotEquals(java, "java");
        assertEquals("Tag[java]", java.toString());
    }

    /** The publisher holds its embedded address and can be renamed. */
    @Test
    void publisherKeepsItsAddress() {
        Address address = new Address("10 Fleet St", "London", "UK");
        Publisher p = new Publisher("Old Name", address);
        assertNull(p.getId());
        assertSame(address, p.getAddress());
        p.setName("Addison-Wesley");
        assertEquals("Addison-Wesley", p.getName());
        assertEquals("Publisher[Addison-Wesley]", p.toString());
    }

    /** Keywords share one comma-separated column, so a keyword with a comma would come back as two. */
    @Test
    void keywordWithACommaIsRejected() {
        KeywordsConverter converter = new KeywordsConverter();
        assertEquals(Set.of("api", "java"), converter.convertToEntityAttribute(
                converter.convertToDatabaseColumn(Set.of("java", "api"))));
        assertThrows(IllegalArgumentException.class, () -> converter.convertToDatabaseColumn(Set.of("a,b", "c")));
    }
}
