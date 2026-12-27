package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.hibernate7.caching.CachingLesson;
import com.tutorials.hibernate7.model.Book;
import com.tutorials.hibernate7.model.Publisher;
import com.tutorials.hibernate7.support.Library;
import com.tutorials.hibernate7.support.SampleData;
import org.hibernate.CacheMode;
import org.hibernate.StatelessSession;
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

    /** A bulk HQL update evicts its entity's region; a native update without table names evicts every region. */
    @Test
    void nativeUpdateEvictsMoreThanHql() {
        try (Library library = CachingLesson.open("unit_caching_evict")) {
            SampleData.seed(library);
            Long id = library.fromTransaction(s -> s.createSelectionQuery(
                    "select p.id from Publisher p where p.name = 'Manning'", Long.class).getSingleResult());
            library.fromTransaction(s -> s.find(Publisher.class, id));
            library.inTransaction(s -> s.createMutationQuery("update Book b set b.price = b.price + 1").executeUpdate());
            assertTrue(library.sessionFactory().getCache().containsEntity(Publisher.class, id));
            library.inTransaction(s -> s.createNativeMutationQuery("update book set price = price - 1").executeUpdate());
            assertFalse(library.sessionFactory().getCache().containsEntity(Publisher.class, id));
        }
    }

    /** Since Hibernate 7 a StatelessSession reads and fills the second-level cache unless told to ignore it. */
    @Test
    void statelessSessionUsesTheSecondLevelCache() {
        try (Library library = CachingLesson.open("unit_caching_stateless")) {
            SampleData.seed(library);
            library.sessionFactory().getCache().evictAllRegions();
            Long id = library.fromTransaction(s -> s.createSelectionQuery(
                    "select b.id from Book b where b.isbn = 'B01'", Long.class).getSingleResult());
            library.resetCounters();
            for (int i = 0; i < 2; i++) {
                try (StatelessSession session = library.sessionFactory().openStatelessSession()) {
                    session.get(Book.class, id);
                }
            }
            assertEquals(1, library.statements(), "the second session is served by the cache");
            try (StatelessSession session = library.sessionFactory().openStatelessSession()) {
                session.setCacheMode(CacheMode.IGNORE);
                session.get(Book.class, id);
            }
            assertEquals(2, library.statements());
        }
    }
}
