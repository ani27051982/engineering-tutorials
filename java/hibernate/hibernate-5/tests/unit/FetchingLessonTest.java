package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.hibernate5.fetching.FetchingLesson;
import com.tutorials.hibernate5.support.Library;
import com.tutorials.hibernate5.support.SampleData;
import org.hibernate.LazyInitializationException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for lesson 4: statement counts of N+1 and its three fixes.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FetchingLessonTest {

    private static Library library;

    @BeforeAll
    static void seed() {
        library = Library.open("unit_fetching");
        SampleData.seed(library);
    }

    @AfterAll
    static void close() {
        library.close();
    }

    /** One query for the authors plus one per author. */
    @Test
    void nPlusOneRunsOneQueryPerAuthor() {
        assertEquals(1 + SampleData.AUTHORS, FetchingLesson.nPlusOne(library));
    }

    /** join fetch and an entity graph need one query, without duplicate authors. */
    @Test
    void joinFetchAndEntityGraphNeedOneQuery() {
        // Hibernate 5: one entry per joined row (10 books) unless the query says distinct.
        assertArrayEquals(new long[] {1, SampleData.BOOKS}, FetchingLesson.joinFetch(library));
        assertArrayEquals(new long[] {1, SampleData.AUTHORS}, FetchingLesson.joinFetchDistinct(library));
        assertArrayEquals(new long[] {1, SampleData.AUTHORS}, FetchingLesson.entityGraph(library));
    }

    /**
     * Batch size 3 loads 7 collections in ceil(7/3) = 3 queries. Closes the shared library first:
     * on a real database two open libraries would share (and drop) one namespace.
     */
    @Test
    void batchFetchingGroupsCollections() {
        close();
        try {
            assertEquals(1 + 3, FetchingLesson.batchFetching());
        } finally {
            seed();
        }
    }

    /** The proxy knows its id without a query. */
    @Test
    void proxyIdNeedsNoQuery() {
        String text = FetchingLesson.lazyProxy(library);
        assertTrue(text.startsWith("author proxy initialized=false"), text);
        assertTrue(text.contains("after 1 statement,"), text);
    }

    /** Error path: a lazy collection touched after close. */
    @Test
    void lazyCollectionAfterCloseThrows() {
        assertEquals(LazyInitializationException.class.getName(), FetchingLesson.lazyInitializationException(library));
    }
}
