package integration;

import com.tutorials.springboot2.SpringBoot2TutorialApplication;
import org.springframework.test.context.ContextConfiguration;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tutorials.springboot2.catalog.BookController;
import com.tutorials.springboot2.catalog.BookService;
import com.tutorials.springboot2.catalog.InvalidBookException;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The {@code @WebMvcTest} <b>slice</b>: Boot starts only the MVC layer (controllers, advice, Jackson,
 * validation, converters) for the named controller, and no services, repositories or database.
 *
 * <p>Missing collaborators are supplied with {@code @MockBean}, which puts a Mockito mock into the
 * Spring context (Boot 3.4 deprecated it in favour of Framework's {@code @MockitoBean}, and Boot 4
 * removed it). Unlike the standalone unit test, this uses Boot's real configuration, e.g. the
 * auto-configured ObjectMapper and validator.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@WebMvcTest(BookController.class)
@ContextConfiguration(classes = SpringBoot2TutorialApplication.class)
class BookControllerWebMvcTest {

    @Autowired
    private MockMvc mvc;

    @MockBean
    private BookService service;

    @Test
    void authorQueryParameterIsPassedToTheService() throws Exception {
        when(service.list("Eric Evans")).thenReturn(List.of());

        mvc.perform(get("/api/books").param("author", "Eric Evans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());
        verify(service).list("Eric Evans");
    }

    @Test
    void invalidRequestNeverReachesTheService() throws Exception {
        mvc.perform(post("/api/books").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[0]").value("author: must not be blank"));
        verifyNoInteractions(service);
    }

    @Test
    void duplicateIsbnIsA409Conflict() throws Exception {
        when(service.create(any())).thenThrow(new InvalidBookException("duplicate-isbn", "already there"));

        mvc.perform(post("/api/books").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"isbn\":\"9780134757599\",\"title\":\"T\",\"author\":\"A\",\"publishedYear\":2018,\"copies\":1}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("duplicate-isbn"));
    }
}
