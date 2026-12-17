package unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;

import com.tutorials.springmvc7.catalog.BookRepository;
import com.tutorials.springmvc7.catalog.BookService;
import com.tutorials.springmvc7.catalog.CatalogConfig;
import com.tutorials.springmvc7.catalog.Genre;
import com.tutorials.springmvc7.query.BookQuery;
import com.tutorials.springmvc7.query.SearchController;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;

import support.StandaloneSetup;

/**
 * Unit tests of the HTTP QUERY search: the criteria object on its own, then the controller
 * through a standalone {@code RestTestClient} using {@code method(HttpMethod.QUERY)}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SearchQueryTest {

    private BookService books;
    private RestTestClient client;

    @BeforeEach
    void setUp() {
        BookRepository repository = new BookRepository();
        CatalogConfig.seed(repository);
        books = new BookService(repository, Clock.systemUTC());
        client = StandaloneSetup.client(new SearchController(books));
    }

    /** No criteria: everything matches, default limit 10. */
    @Test
    void emptyQueryMatchesAllWithDefaultLimit() {
        BookQuery query = new BookQuery(null, null, null, null, null);
        assertThat(books.find(query.toPredicate(), query.effectiveLimit())).hasSize(5);
        assertThat(query.effectiveLimit()).isEqualTo(BookQuery.DEFAULT_LIMIT);
    }

    /** Criteria combine with AND; text matching ignores case. */
    @Test
    void criteriaAreCombined() {
        BookQuery query = new BookQuery("CODE", "martin", 2000, Genre.SOFTWARE, null);
        assertThat(books.find(query.toPredicate(), 10)).singleElement()
                .satisfies(b -> assertThat(b.title()).isEqualTo("Clean Code"));
    }

    /** The limit is clamped to [1, 50]. */
    @Test
    void limitIsClamped() {
        assertThat(new BookQuery(null, null, null, null, 0).effectiveLimit()).isEqualTo(1);
        assertThat(new BookQuery(null, null, null, null, 500).effectiveLimit()).isEqualTo(BookQuery.MAX_LIMIT);
    }

    /** A QUERY request with a JSON body is mapped and answered like a GET would be. */
    @Test
    void queryMethodCarriesCriteriaInTheBody() {
        client.method(HttpMethod.QUERY).uri("/api/search")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"genre\":\"fiction\",\"publishedAfter\":1900}")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.count").isEqualTo(1)
                .jsonPath("$.books[0].title").isEqualTo("To Kill a Mockingbird");
    }

    /** GET is not mapped on the search URL: 405, and the Allow header advertises QUERY. */
    @Test
    void getOnSearchUrlIsMethodNotAllowed() {
        client.get().uri("/api/search").exchange()
                .expectStatus().isEqualTo(405)
                .expectHeader().valueEquals("Allow", "QUERY");
    }
}
