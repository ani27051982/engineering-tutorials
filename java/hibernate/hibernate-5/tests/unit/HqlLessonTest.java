package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.hibernate5.criteria.CriteriaLesson;
import com.tutorials.hibernate5.dto.AuthorStats;
import com.tutorials.hibernate5.dto.BookSummary;
import com.tutorials.hibernate5.hql.HqlLesson;
import com.tutorials.hibernate5.model.Genre;
import com.tutorials.hibernate5.support.Library;
import com.tutorials.hibernate5.support.SampleData;
import com.tutorials.hibernate5.support.SqlLog;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.hibernate.cfg.AvailableSettings;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for lesson 6: HQL queries over the sample library.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class HqlLessonTest {

    /** Parameters, projections, joins, aggregates and pagination. */
    @Test
    void readQueries() {
        try (Library library = Library.open("unit_hql_read")) {
            SampleData.seed(library);
            assertEquals(List.of("Homo Deus", "Sapiens"), HqlLesson.titlesByGenre(library, Genre.HISTORY));
            assertEquals(List.of("Emma", "Pride and Prejudice"), HqlLesson.cheaperThan(library, BigDecimal.TEN));
            List<BookSummary> summaries = HqlLesson.programmingSummaries(library);
            assertEquals(5, summaries.size());
            assertEquals("Java Concurrency in Practice", summaries.get(0).title());
            assertEquals(List.of("High-Performance Java Persistence (Vlad Mihalcea)"), HqlLesson.selfPublished(library));
            List<AuthorStats> stats = HqlLesson.prolificAuthors(library);
            assertEquals(List.of("Jane Austen", "Joshua Bloch", "Yuval Noah Harari"),
                    stats.stream().map(AuthorStats::author).collect(Collectors.toList()));
            assertEquals(42.495, stats.get(1).averagePrice(), 0.0001);
            assertEquals(List.of("Java Concurrency in Practice", "Java Puzzlers", "On the Origin of Species",
                    "Pride and Prejudice"), HqlLesson.page(library, 1, 4));
            assertEquals(List.of("Effective Java: bestseller,java", "High-Performance Java Persistence: java",
                    "Java Concurrency in Practice: bestseller,java", "Java Puzzlers: java", "Spring in Action: java"),
                    HqlLesson.tagsPerBook(library));
        }
    }

    /** Bulk statements change rows but not entities already loaded. */
    @Test
    void bulkStatements() {
        try (Library library = Library.open("unit_hql_bulk")) {
            SampleData.seed(library);
            assertArrayEquals(new String[] {"2", "14.99", "16.49"}, HqlLesson.bulkUpdate(library));
            assertEquals(1, HqlLesson.deleteUnusedTags(library));
        }
    }

    /** Titles can repeat: without the id as a tie-breaker two pages may show the same book and skip another. */
    @Test
    void pagesAreOrderedBySomethingUnique() {
        SqlLog log = new SqlLog();
        try (Library library = Library.open("unit_hql_page", Map.of(AvailableSettings.STATEMENT_INSPECTOR, log))) {
            HqlLesson.page(library, 0, 4);
            assertTrue(log.last().matches(".* order by [^,]+, ?\\S+\\.id\\b.*"), log.last());
            CriteriaLesson.page(library, 0, 4);
            assertTrue(log.last().matches(".* order by [^,]+, ?\\S+\\.id\\b.*"), log.last());
        }
    }
}
