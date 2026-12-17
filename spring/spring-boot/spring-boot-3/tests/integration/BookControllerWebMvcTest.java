package integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tutorials.springboot3.SpringBoot3TutorialApplication;
import com.tutorials.springboot3.catalog.BookController;
import com.tutorials.springboot3.catalog.BookResponse;
import com.tutorials.springboot3.catalog.BookService;
import com.tutorials.springboot3.httpclient.PricingService;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * {@code @WebMvcTest} slice with the two Boot 3.4 / Framework 6.2 testing upgrades:
 * <ul>
 *   <li>{@code @MockitoBean} (Spring Framework) replaces Boot's {@code @MockBean} (deprecated in 3.4,
 *       removed in 4.0);</li>
 *   <li>{@link MockMvcTester} is auto-configured next to {@code MockMvc} when AssertJ is on the classpath.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@WebMvcTest(BookController.class)
@ContextConfiguration(classes = SpringBoot3TutorialApplication.class)
class BookControllerWebMvcTest {

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private BookService books;

    @MockitoBean
    private PricingService pricing;

    @Test
    void listUsesBootsObjectMapperForRecords() {
        when(books.list(null)).thenReturn(List.of(new BookResponse(1L, "9780134757599", "Refactoring", "Martin Fowler", 2018, 2)));

        assertThat(mvc.get().uri("/api/books"))
                .hasStatusOk()
                .bodyJson().isLenientlyEqualTo("[{\"id\":1,\"title\":\"Refactoring\",\"publishedYear\":2018}]");
    }

    @Test
    void invalidRequestNeverReachesTheService() {
        assertThat(mvc.post().uri("/api/books").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson().extractingPath("$.title").isEqualTo("Validation failed");
        verifyNoInteractions(books);
    }

    @Test
    void wrongPathVariableTypeIsA400Problem() {
        assertThat(mvc.get().uri("/api/books/abc"))
                .hasStatus(HttpStatus.BAD_REQUEST)
                .hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
    }
}
