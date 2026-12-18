package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.tutorials.hibernate5.dto.AuthorStats;
import com.tutorials.hibernate5.dto.BookSummary;
import java.math.BigDecimal;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the two DTOs that HQL constructor expressions fill (Java 11 has no records, so they
 * are written by hand): every field takes part in equals and hashCode, and toString is readable.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DtoValuesTest {

    @Test
    void bookSummaryComparesEveryField() {
        BookSummary s = new BookSummary("Effective Java", "Joshua Bloch", new BigDecimal("45.00"));
        assertEquals("Effective Java", s.title());
        assertEquals("Joshua Bloch", s.authorName());
        assertEquals(new BigDecimal("45.00"), s.price());
        assertEquals(s, s);
        assertEquals(s, new BookSummary("Effective Java", "Joshua Bloch", new BigDecimal("45.00")));
        assertEquals(s.hashCode(), new BookSummary("Effective Java", "Joshua Bloch", new BigDecimal("45.00")).hashCode());
        assertNotEquals(s, new BookSummary("Java Puzzlers", "Joshua Bloch", new BigDecimal("45.00")));
        assertNotEquals(s, new BookSummary("Effective Java", "Someone Else", new BigDecimal("45.00")));
        assertNotEquals(s, new BookSummary("Effective Java", "Joshua Bloch", new BigDecimal("40.00")));
        assertNotEquals(s, "Effective Java");
        assertEquals("Effective Java by Joshua Bloch (45.00)", s.toString());
    }

    @Test
    void authorStatsComparesEveryField() {
        AuthorStats a = new AuthorStats("Joshua Bloch", 2, 42.5);
        assertEquals("Joshua Bloch", a.author());
        assertEquals(2, a.books());
        assertEquals(42.5, a.averagePrice());
        assertEquals(a, a);
        assertEquals(a, new AuthorStats("Joshua Bloch", 2, 42.5));
        assertEquals(a.hashCode(), new AuthorStats("Joshua Bloch", 2, 42.5).hashCode());
        assertNotEquals(a, new AuthorStats("Joshua Bloch", 3, 42.5));
        assertNotEquals(a, new AuthorStats("Joshua Bloch", 2, 40.0));
        assertNotEquals(a, new AuthorStats("Brian Goetz", 2, 42.5));
        assertNotEquals(a, "Joshua Bloch");
        assertEquals("Joshua Bloch: 2 books, avg 42.50", a.toString());
    }
}
