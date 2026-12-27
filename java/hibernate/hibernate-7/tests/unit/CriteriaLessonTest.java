package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.hibernate7.criteria.CriteriaLesson;
import com.tutorials.hibernate7.model.Genre;
import com.tutorials.hibernate7.support.Library;
import com.tutorials.hibernate7.support.SampleData;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for lesson 7: Criteria queries, including the dynamic search.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CriteriaLessonTest {

    /** Each optional filter narrows the search; none returns everything. */
    @Test
    void dynamicSearchCombinesOnlyGivenFilters() {
        try (Library library = Library.open("unit_criteria_search")) {
            SampleData.seed(library);
            assertEquals(SampleData.BOOKS, CriteriaLesson.search(library, null, null, null).size());
            assertEquals(5, CriteriaLesson.search(library, Genre.PROGRAMMING, null, null).size());
            assertEquals(List.of("High-Performance Java Persistence", "Java Puzzlers"),
                    CriteriaLesson.search(library, null, new BigDecimal("40"), "JAVA"));
            assertEquals(List.of(), CriteriaLesson.search(library, Genre.FICTION, null, "java"));
        }
    }

    /** Hibernate 7's Restriction API finds exactly what the Criteria search finds. */
    @Test
    void restrictionApiMatchesCriteriaSearch() {
        try (Library library = Library.open("unit_criteria_restrictions")) {
            SampleData.seed(library);
            assertEquals(CriteriaLesson.search(library, null, new BigDecimal("40"), "JAVA"),
                    CriteriaLesson.searchWithRestrictions(library, null, new BigDecimal("40"), "JAVA"));
            assertEquals(CriteriaLesson.search(library, Genre.PROGRAMMING, null, null),
                    CriteriaLesson.searchWithRestrictions(library, Genre.PROGRAMMING, null, null));
            assertEquals(SampleData.BOOKS, CriteriaLesson.searchWithRestrictions(library, null, null, null).size());
        }
    }

    /** The fixed queries and the CriteriaUpdate. */
    @Test
    void fixedQueriesAndUpdate() {
        try (Library library = Library.open("unit_criteria_fixed")) {
            SampleData.seed(library);
            assertEquals(List.of("Homo Deus", "Sapiens"), CriteriaLesson.titlesByGenre(library, Genre.HISTORY));
            assertEquals(List.of("High-Performance Java Persistence"), CriteriaLesson.selfPublished(library));
            assertEquals(3, CriteriaLesson.prolificAuthors(library).size());
            assertEquals(2, CriteriaLesson.discountFiction(library));
        }
    }

    /** % and _ typed by a user are ordinary characters, not LIKE wildcards; no title contains them. */
    @Test
    void searchTreatsWildcardsAsText() {
        try (Library library = Library.open("unit_criteria_wildcards")) {
            SampleData.seed(library);
            assertEquals(List.of(), CriteriaLesson.search(library, null, null, "_"));
            assertEquals(List.of(), CriteriaLesson.search(library, null, null, "%"));
            assertEquals(List.of(), CriteriaLesson.searchWithRestrictions(library, null, null, "_"));
            assertEquals(List.of(), CriteriaLesson.searchWithRestrictions(library, null, null, "%"));
            assertEquals(List.of("High-Performance Java Persistence"),
                    CriteriaLesson.search(library, null, null, "high-"));
            assertEquals(SampleData.BOOKS, CriteriaLesson.search(library, null, null, "").size());
        }
    }
}
