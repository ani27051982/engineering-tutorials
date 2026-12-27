package unit;

import com.tutorials.springmvc6.binding.SearchController;
import com.tutorials.springmvc6.catalog.BookRepository;
import com.tutorials.springmvc6.catalog.BookService;
import com.tutorials.springmvc6.catalog.CatalogConfig;
import com.tutorials.springmvc6.httpinterface.CatalogApiController;
import com.tutorials.springmvc6.problem.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for record constructor binding ({@code binding}) and for the server side of an HTTP
 * interface ({@code httpinterface}), standalone with a real in-memory service.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BindingAndHttpInterfaceTest {

    private MockMvcTester mvc;

    @BeforeEach
    void setUp() {
        BookRepository repository = new BookRepository();
        CatalogConfig.SEED.forEach(repository::save);
        BookService service = new BookService(repository);
        mvc = MockMvcTester.create(MockMvcBuilders
                .standaloneSetup(new SearchController(service), new CatalogApiController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build());
    }

    @Test
    void bindParamMapsQueryParameterQToTheAuthorComponent() {
        assertThat(mvc.get().uri("/api/books/search?q=walls"))
                .hasStatusOk().bodyJson().extractingPath("$[*].title").asArray().containsExactly("Spring in Action");
    }

    @Test
    void nestedRecordIsBoundThroughItsConstructor() {
        assertThat(mvc.get().uri("/api/books/search?years.from=2010&years.to=2020"))
                .hasStatusOk().bodyJson().extractingPath("$[*].year").asArray().containsExactly(2018);
    }

    @Test
    void enumComponentSelectsTheOrder() {
        assertThat(mvc.get().uri("/api/books/search?sort=YEAR"))
                .hasStatusOk().bodyJson().extractingPath("$[*].year").asArray().containsExactly(2006, 2018, 2022);
    }

    @Test
    void unconvertibleComponentIsABadRequest() {
        assertThat(mvc.get().uri("/api/books/search?years.from=last-year&sort=title"))
                .hasStatus(HttpStatus.BAD_REQUEST)
                // Spring's own message here names our Java classes; the client gets a neutral one.
                .bodyJson().extractingPath("$.errors")
                .isEqualTo(Map.of("sort", "has an invalid value", "years.from", "has an invalid value"));
    }

    @Test
    void controllerImplementingAnHttpInterfaceIsMappedFromItsAnnotations() {
        assertThat(mvc.get().uri("/api/catalog/summary"))
                .hasStatusOk().bodyJson().isEqualTo("{\"books\":3,\"authors\":3,\"oldestYear\":2006,\"newestYear\":2022}");
    }

    @Test
    void requestParamDeclaredOnTheInterfaceIsHonoured() {
        assertThat(mvc.get().uri("/api/catalog/titles?author=bloch"))
                .hasStatusOk().bodyJson().isEqualTo("[\"Effective Java\"]");
    }
}
