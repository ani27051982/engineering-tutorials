package regression;

import com.tutorials.springmvc5.bootstrap.WebConfig;
import com.tutorials.springmvc5.catalog.BookNotFoundException;
import com.tutorials.springmvc5.catalog.CatalogConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Named regression tests: each one pins a behaviour that is easy to break by accident (often by
 * a framework upgrade) and says in its name what it guards. Several of them document exactly
 * what changes when moving to Spring 6 (see the README's upgrade section).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
@SpringJUnitWebConfig({CatalogConfig.class, WebConfig.class, BehaviourPinsTest.RouteWithoutOnError.class})
@DirtiesContext // one test adds a book: do not hand this modified context to other classes
class BehaviourPinsTest {

    private MockMvc mvc;

    @BeforeEach
    void setUp(WebApplicationContext context) {
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @Test
    void trailingSlashStillMatchesInSpring5() throws Exception {
        // Spring 6 disables trailing slash matching: this request returns 404 there.
        mvc.perform(get("/api/books/")).andExpect(status().isOk());
    }

    @Test
    void pathExtensionDoesNotSelectTheFormat() throws Exception {
        // Suffix pattern matching is off (the default since 5.3; the switches are gone in 7): "/api/books.csv" is no alias.
        mvc.perform(get("/api/books.csv")).andExpect(status().isNotFound());
    }

    @Test
    void wildcardAcceptGetsJsonNotCsv() throws Exception {
        mvc.perform(get("/api/books").accept(MediaType.ALL))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON));
    }

    @Test
    void limitBoundariesAreInclusive() throws Exception {
        mvc.perform(get("/api/books").param("limit", "100")).andExpect(status().isOk());
        mvc.perform(get("/api/books").param("limit", "101")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/books").param("limit", "1")).andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void clientCannotChooseTheIdOfANewBook() throws Exception {
        // BookRequest has no id and unknown JSON properties are ignored (Spring's Jackson default),
        // so a client-supplied "id" is silently dropped and the server assigns the next id.
        mvc.perform(post("/api/books").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":999,\"title\":\"Refactoring\",\"author\":\"Martin Fowler\",\"isbn\":\"9780134757599\",\"year\":2018}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(not(999)));
    }

    @Test
    void controllerAdviceDoesNotApplyToFunctionalRoutes() throws Exception {
        // The functional 404 comes from onError, with the same ApiError shape as the advice's.
        mvc.perform(get("/fn/books/77"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("No book with id 77"))
                .andExpect(jsonPath("$.path").value("/fn/books/77"));
        // The proof: the same exception from a route without onError reaches nobody. The advice,
        // which knows BookNotFoundException, is not asked, and the container would answer 500.
        assertThatThrownBy(() -> mvc.perform(get("/fn/no-on-error")))
                .hasCauseInstanceOf(BookNotFoundException.class);
    }

    /** A functional route that declares no {@code onError}. */
    @Configuration
    static class RouteWithoutOnError {

        @Bean
        RouterFunction<ServerResponse> bareRoute() {
            return RouterFunctions.route()
                    .GET("/fn/no-on-error", request -> {
                        throw new BookNotFoundException(77);
                    })
                    .build();
        }
    }
}
