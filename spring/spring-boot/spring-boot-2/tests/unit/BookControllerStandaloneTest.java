package unit;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tutorials.springboot2.catalog.ApiErrorHandler;
import com.tutorials.springboot2.catalog.Book;
import com.tutorials.springboot2.catalog.BookController;
import com.tutorials.springboot2.catalog.BookNotFoundException;
import com.tutorials.springboot2.catalog.BookResponse;
import com.tutorials.springboot2.catalog.BookService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

/**
 * Unit tests of {@link BookController} with <b>standalone</b> MockMvc: no Spring context at all.
 *
 * <p>{@code MockMvcBuilders.standaloneSetup} wires just the controller, the advice and a validator,
 * so we test request mapping, JSON conversion, {@code @Valid} and error handling in milliseconds.
 * Compare with {@code integration.BookControllerWebMvcTest}, which uses the {@code @WebMvcTest} slice.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BookControllerStandaloneTest {

    private final BookService service = mock(BookService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        // Bean Validation needs a validator; in a Boot app it is auto-configured.
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        mvc = MockMvcBuilders.standaloneSetup(new BookController(service))
                .setControllerAdvice(new ApiErrorHandler())
                .setValidator(validator)
                .build();
    }

    @Test
    void getReturnsTheBookAsJson() throws Exception {
        when(service.get(1L)).thenReturn(book(1L));

        mvc.perform(get("/api/books/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Refactoring"))
                .andExpect(jsonPath("$.isbn").value("9780134757599"));
    }

    @Test
    void unknownIdIsA404WithTheErrorBody() throws Exception {
        when(service.get(9L)).thenThrow(new BookNotFoundException(9L));

        mvc.perform(get("/api/books/9"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("not-found"))
                .andExpect(jsonPath("$.message").value("Book 9 not found"));
    }

    @Test
    void invalidBodyIsA400ListingEveryField() throws Exception {
        mvc.perform(post("/api/books").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"isbn\":\"\",\"title\":\"\",\"author\":\"x\",\"publishedYear\":1200,\"copies\":-1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("validation-failed"))
                // isbn breaks two rules (blank + pattern), so 5 entries for 4 fields.
                .andExpect(jsonPath("$.fieldErrors.length()").value(5));
    }

    @Test
    void createReturns201WithLocationHeader() throws Exception {
        when(service.create(any())).thenReturn(book(5L));

        mvc.perform(post("/api/books").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"isbn\":\"978-0-13-475759-9\",\"title\":\"Refactoring\",\"author\":\"Martin Fowler\","
                                + "\"publishedYear\":2018,\"copies\":2}"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "http://localhost/api/books/5"))
                .andExpect(jsonPath("$.id").value(5));
    }

    @Test
    void locationLeavesOutTheQueryOfTheRequest() throws Exception {
        when(service.create(any())).thenReturn(book(5L));

        mvc.perform(post("/api/books?source=import").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"isbn\":\"978-0-13-475759-9\",\"title\":\"Refactoring\",\"author\":\"Martin Fowler\","
                                + "\"publishedYear\":2018,\"copies\":2}"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "http://localhost/api/books/5"));
    }

    @Test
    void malformedJsonIsA400NotA500() throws Exception {
        mvc.perform(post("/api/books").contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("malformed-json"));
    }

    /** Builds a response DTO with a given id (the entity's id is normally set by the database). */
    private static BookResponse book(long id) {
        Book entity = new Book("9780134757599", "Refactoring", "Martin Fowler", 2018, 2);
        ReflectionTestUtils.setField(entity, "id", id);
        return BookResponse.from(entity);
    }
}
