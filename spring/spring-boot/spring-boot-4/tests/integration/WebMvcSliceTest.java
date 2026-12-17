package integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

import java.util.List;

import com.tutorials.springboot4.catalog.Book;
import com.tutorials.springboot4.catalog.BookNotFoundException;
import com.tutorials.springboot4.catalog.BookService;
import com.tutorials.springboot4.catalog.Genre;
import com.tutorials.springboot4.versioning.ApiVersionConfiguration;
import com.tutorials.springboot4.versioning.BookController;

import com.tutorials.springboot4.SpringBoot4TutorialApplication;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * A {@code @WebMvcTest} slice: only the MVC layer, with the service replaced by
 * {@link MockitoBean} ({@code @MockBean} is gone in Boot 4) and asserted with {@link MockMvcTester}.
 *
 * <p>New package in Boot 4: {@code org.springframework.boot.webmvc.test.autoconfigure}. The slice
 * still applies {@code spring.mvc.apiversion.*} and the {@code @JacksonComponent}.
 *
 * <p>{@code @ContextConfiguration} names the application class because the tests are not in its
 * package; the slice still filters which beans are created.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@WebMvcTest(BookController.class)
@ContextConfiguration(classes = SpringBoot4TutorialApplication.class)
@Import(ApiVersionConfiguration.class)
class WebMvcSliceTest {

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private BookService books;

    /** Helper: a book with an id, as the database would return it. */
    private static Book book(long id, String title, Genre genre) {
        Book book = new Book("97800000000" + id + "1", title, null, "Some Author", 2000, genre);
        ReflectionTestUtils.setField(book, "id", id);
        return book;
    }

    /** v2 shape from the mocked service. */
    @Test
    void listV2FromMockedService() {
        given(books.byGenre(null)).willReturn(List.of(book(1, "One", Genre.HISTORY), book(2, "Two", Genre.FICTION)));
        assertThat(mvc.get().uri("/api/books").header("API-Version", "2.0"))
                .hasStatusOk()
                .bodyJson().extractingPath("$[*].genre").asArray().containsExactly("history", "fiction");
    }

    /** The service's ErrorResponseException becomes a problem response. */
    @Test
    void notFoundFromService() {
        given(books.get(7)).willThrow(new BookNotFoundException(7));
        assertThat(mvc.get().uri("/api/books/7").header("API-Version", "2.0"))
                .hasStatus(404)
                .hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
                .bodyJson().extractingPath("$.bookId").isEqualTo(7);
    }

    /** Validation stops a bad body before the mocked service is called. */
    @Test
    void validationRejectsBadBody() {
        assertThat(mvc.post().uri("/api/books").header("API-Version", "2.0")
                .contentType(MediaType.APPLICATION_JSON).content("{\"isbn\":\"x\"}"))
                .hasStatus(400);
    }
}
