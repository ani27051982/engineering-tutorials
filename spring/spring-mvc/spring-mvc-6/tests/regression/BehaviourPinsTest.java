package regression;

import com.tutorials.springmvc6.bootstrap.WebConfig;
import com.tutorials.springmvc6.catalog.CatalogConfig;
import com.tutorials.springmvc6.observability.ObservabilityConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.web.context.WebApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Named regression tests for behaviour that is easy to break, most of it changed by the 5 to 6
 * upgrade or about to change in 7. MockMvc on the web context, deliberately <em>without</em> the
 * servlet filters of the initializer, to see the bare Spring MVC behaviour.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
@SpringJUnitWebConfig({CatalogConfig.class, ObservabilityConfig.class, WebConfig.class})
@DirtiesContext
class BehaviourPinsTest {

    private MockMvcTester mvc;

    @BeforeEach
    void setUp(WebApplicationContext context) {
        mvc = MockMvcTester.from(context);
    }

    @Test
    void trailingSlashNoLongerMatchesWithoutTheFilter() {
        // Spring 5 answered 200 here (see spring-mvc-5 BehaviourPinsTest); Spring 6 says 404.
        assertThat(mvc.get().uri("/api/books/")).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void suffixIsPartOfThePathVariableNotAFormat() {
        // No suffix pattern matching: "1.json" is the id, which is not a number -> 400.
        assertThat(mvc.get().uri("/api/books/1.json")).hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void problemInstanceIsFilledWithTheRequestPath() {
        // Spring 6.x sets "instance" when the handler leaves it empty; Spring 7.1 stops doing that.
        assertThat(mvc.get().uri("/api/books/42"))
                .bodyJson().extractingPath("$.instance").isEqualTo("/api/books/42");
    }

    @Test
    void literalSearchPathWinsOverTheIdTemplate() {
        // "/api/books/search" is more specific than "/api/books/{id}", so it is never parsed as an id.
        assertThat(mvc.get().uri("/api/books/search")).hasStatusOk();
    }

    @Test
    void unknownQueryParametersAreIgnoredByConstructorBinding() {
        assertThat(mvc.get().uri("/api/books/search?colour=red")).hasStatusOk()
                .bodyJson().extractingPath("$.length()").isEqualTo(3);
    }

    @Test
    void validationErrorsAreProblemJsonNotPlainJson() {
        assertThat(mvc.post().uri("/api/books").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .hasStatus(HttpStatus.BAD_REQUEST)
                .hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
    }
}
