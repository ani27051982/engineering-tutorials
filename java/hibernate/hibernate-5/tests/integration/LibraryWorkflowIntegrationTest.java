package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.hibernate5.bootstrapping.BootstrappingLesson;
import com.tutorials.hibernate5.caching.CachingLesson;
import com.tutorials.hibernate5.criteria.CriteriaLesson;
import com.tutorials.hibernate5.hql.HqlLesson;
import com.tutorials.hibernate5.locking.LockingLesson;
import com.tutorials.hibernate5.model.Book;
import com.tutorials.hibernate5.model.Genre;
import com.tutorials.hibernate5.nativequery.NativeQueryLesson;
import com.tutorials.hibernate5.support.Db;
import com.tutorials.hibernate5.support.Library;
import com.tutorials.hibernate5.support.SampleData;
import com.tutorials.hibernate5.support.Schema;
import java.math.BigDecimal;
import java.util.List;
import java.util.stream.Collectors;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration tests: several lessons working on the same library.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class LibraryWorkflowIntegrationTest {

    /** HQL, Criteria and native SQL answer the same questions with the same rows. */
    @Test
    void hqlCriteriaAndNativeSqlAgree() {
        try (Library library = Library.open("it_agree")) {
            SampleData.seed(library);
            for (Genre genre : Genre.values()) {
                assertEquals(HqlLesson.titlesByGenre(library, genre), CriteriaLesson.titlesByGenre(library, genre));
            }
            assertEquals(HqlLesson.programmingSummaries(library), CriteriaLesson.programmingSummaries(library));
            assertEquals(HqlLesson.prolificAuthors(library), CriteriaLesson.prolificAuthors(library));
            assertEquals(HqlLesson.page(library, 2, 3), CriteriaLesson.page(library, 2, 3));
            assertEquals(HqlLesson.tagsPerBook(library), NativeQueryLesson.tagsPerBook(library));
            List<String> fromHql = HqlLesson.selfPublished(library).stream()
                    .map(line -> line.substring(0, line.indexOf(" ("))).collect(Collectors.toList());
            assertEquals(fromHql, CriteriaLesson.selfPublished(library));
        }
    }

    /** The XML and the native bootstrap create the same tables. */
    @Test
    void bothBootstrapsCreateTheSameSchema() {
        List<String> xmlTables;
        try (SessionFactory xml = BootstrappingLesson.fromXml(Db.current())) {
            xmlTables = BootstrappingLesson.inTransaction(xml, Schema::tables);
        }
        try (SessionFactory programmatic = BootstrappingLesson.programmatic(Db.current(), "it_schema", "create-drop")) {
            assertEquals(xmlTables, BootstrappingLesson.inTransaction(programmatic, Schema::tables));
        }
        assertTrue(xmlTables.containsAll(List.of("author", "book", "book_detail", "book_tag", "publisher", "tag")));
    }

    /**
     * With the L2 cache on, the loser of a version conflict cannot overwrite the row, and the cache
     * never serves the loser's change. (READ_WRITE soft-locks the entry during the failed update,
     * so the next reads may go to the database until the lock times out: correct, just slower.)
     */
    @Test
    void optimisticLockingStillWorksWithTheSecondLevelCache() {
        try (Library library = CachingLesson.open("it_cache_lock")) {
            SampleData.seed(library);
            String result = LockingLesson.concurrentUpdate(library);
            assertTrue(result.matches(".*OptimisticLockException <- Stale(Object)?StateException.*"), result);
            Long id = library.fromTransaction(s -> s.createQuery(
                    "select b.id from Book b where b.isbn = 'B05'", Long.class).getSingleResult());
            for (int i = 0; i < 2; i++) { // first read may fill the cache, second may hit it
                Book book = library.fromTransaction(s -> s.find(Book.class, id));
                assertEquals("Java Puzzlers", book.getTitle());
                assertEquals(new BigDecimal("29.99"), book.getPrice());
                assertEquals(1, book.getVersion());
            }
        }
    }
}
