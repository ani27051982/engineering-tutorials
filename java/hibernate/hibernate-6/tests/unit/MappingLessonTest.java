package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.hibernate6.mapping.MappingLesson;
import com.tutorials.hibernate6.model.KeywordsConverter;
import com.tutorials.hibernate6.support.Library;
import com.tutorials.hibernate6.support.SampleData;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for lesson 2: id strategies, enum/converter/JSON storage.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MappingLessonTest {

    /** IDENTITY inserts at persist; SEQUENCE waits for the flush. */
    @Test
    void identityInsertsImmediatelySequenceAtFlush() {
        try (Library library = Library.open("unit_mapping_ids")) {
            long[] counts = MappingLesson.identityVersusSequence(library);
            assertEquals(3, counts[0], "one INSERT per tag at persist");
            assertTrue(counts[1] >= 1, "sequence calls before flush");
            assertEquals(4, counts[2], "author + 3 books inserted at flush");
        }
    }

    /** The enum is stored by name, the converter as text, the map as JSON. */
    @Test
    void storesEnumNameConverterTextAndJson() {
        try (Library library = Library.open("unit_mapping_raw")) {
            SampleData.seed(library);
            List<String> raw = MappingLesson.rawColumns(library);
            assertEquals("genre='PROGRAMMING'", raw.get(0));
            assertEquals("keywords='api,java'", raw.get(1));
            assertTrue(raw.get(2).contains("\"edition\":\"3\""), raw.get(2));
        }
    }

    /** The converter sorts on write and tolerates null and blanks on read. */
    @Test
    void keywordsConverterRoundTrips() {
        KeywordsConverter converter = new KeywordsConverter();
        assertEquals("a,b", converter.convertToDatabaseColumn(Set.of("b", "a")));
        assertEquals(null, converter.convertToDatabaseColumn(Set.of()));
        assertEquals(Set.of("x", "y"), converter.convertToEntityAttribute("y, x"));
        assertTrue(converter.convertToEntityAttribute(null).isEmpty());
    }
}
