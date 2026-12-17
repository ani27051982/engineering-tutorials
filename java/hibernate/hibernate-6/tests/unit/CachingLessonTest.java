package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.hibernate6.caching.CachingLesson;
import com.tutorials.hibernate6.support.Library;
import com.tutorials.hibernate6.support.SampleData;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for lesson 9: second-level and query cache hits.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CachingLessonTest {

    /** A cold find misses and fills the cache; the next session hits it without SQL. */
    @Test
    void secondLevelCacheServesTheSecondSession() {
        try (Library library = CachingLesson.open("unit_caching_l2")) {
            SampleData.seed(library);
            library.sessionFactory().getCache().evictAllRegions();
            Long id = library.fromTransaction(s -> s.createSelectionQuery(
                    "select b.id from Book b where b.isbn = 'B01'", Long.class).getSingleResult());
            assertTrue(CachingLesson.load(library, id).startsWith("1 SELECT, L2 hits 0, misses 1"));
            assertTrue(CachingLesson.load(library, id).startsWith("0 SELECT, L2 hits 1, misses 0"));
        }
    }

    /** The second run of a cacheable query comes from the query cache. */
    @Test
    void queryCacheServesTheSecondRun() {
        try (Library library = CachingLesson.open("unit_caching_query")) {
            SampleData.seed(library);
            assertEquals("2 books, 1 SELECT, query cache hits 0, misses 1", CachingLesson.cachedQuery(library));
            assertEquals("2 books, 0 SELECT, query cache hits 1, misses 0", CachingLesson.cachedQuery(library));
        }
    }
}
