package unit;

import com.tutorials.springmvc6.catalog.Book;
import com.tutorials.springmvc6.catalog.BookNotFoundException;
import com.tutorials.springmvc6.catalog.BookService;
import com.tutorials.springmvc6.fragments.BookUiController;
import com.tutorials.springmvc6.fragments.BookViewResolver;
import com.tutorials.springmvc6.multipart.CoverController;
import com.tutorials.springmvc6.multipart.CoverStore;
import com.tutorials.springmvc6.pathmatching.TrailingSlashSupport;
import com.tutorials.springmvc6.problem.GlobalExceptionHandler;
import com.tutorials.springmvc6.rest.BookController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the multipart, fragment-rendering and trailing-slash features, each with a
 * standalone MockMvc set up with just the pieces it needs.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ServletFeaturesTest {

    private BookService service;

    /** A one-pixel PNG is not needed: the controller only checks the declared content type. */
    private static final byte[] FAKE_PNG = {(byte) 0x89, 'P', 'N', 'G'};

    @BeforeEach
    void setUp() {
        service = Mockito.mock(BookService.class);
        when(service.get(1)).thenReturn(new Book(1L, "Effective Java", "Joshua Bloch", "9780134685991", 2018));
        when(service.get(9)).thenThrow(new BookNotFoundException(9));
    }

    private MockMvcTester coverMvc() {
        return MockMvcTester.create(MockMvcBuilders.standaloneSetup(new CoverController(service, new CoverStore()))
                .setControllerAdvice(new GlobalExceptionHandler()).build());
    }

    /** The JSON part needs its own content type so the JSON converter reads it. */
    private static MockMultipartFile metadata(String json) {
        return new MockMultipartFile("metadata", "", MediaType.APPLICATION_JSON_VALUE, json.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void requestPartBindsJsonAndFileTogether() {
        MockMvcTester mvc = coverMvc();
        assertThat(mvc.post().uri("/api/books/1/cover").multipart()
                .file(metadata("{\"altText\":\"Red cover\",\"credit\":\"Studio\"}"))
                .file(new MockMultipartFile("image", "cover.png", MediaType.IMAGE_PNG_VALUE, FAKE_PNG)))
                .hasStatus(HttpStatus.CREATED)
                .bodyJson().isEqualTo("{\"bookId\":1,\"altText\":\"Red cover\",\"credit\":\"Studio\",\"contentType\":\"image/png\",\"size\":4}");
        // And the stored bytes come back with their media type.
        assertThat(mvc.get().uri("/api/books/1/cover")).hasStatusOk().hasContentType(MediaType.IMAGE_PNG)
                .hasBodyTextEqualTo(new String(FAKE_PNG, StandardCharsets.ISO_8859_1));
    }

    @Test
    void invalidJsonPartIsRejected() {
        assertThat(coverMvc().post().uri("/api/books/1/cover").multipart()
                .file(metadata("{\"altText\":\"\"}"))
                .file(new MockMultipartFile("image", "c.png", MediaType.IMAGE_PNG_VALUE, FAKE_PNG)))
                .hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void errorResponseExceptionsDescribeThemselves() {
        MockMvcTester mvc = coverMvc();
        assertThat(mvc.get().uri("/api/books/1/cover"))
                .hasStatus(HttpStatus.NOT_FOUND)
                .bodyJson().extractingPath("$.title").isEqualTo("Cover not found");
        assertThat(mvc.post().uri("/api/books/1/cover").multipart()
                .file(metadata("{\"altText\":\"x\"}"))
                .file(new MockMultipartFile("image", "c.gif", MediaType.IMAGE_GIF_VALUE, FAKE_PNG)))
                .hasStatus(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
    }

    private MockMvcTester uiMvc() {
        when(service.list(null, BookService.MAX_LIMIT)).thenReturn(List.of(
                new Book(1L, "Effective Java", "Joshua Bloch", "9780134685991", 2018),
                new Book(2L, "Tom & Jerry <script>", "X", "9780321349606", 2006)));
        return MockMvcTester.create(MockMvcBuilders.standaloneSetup(new BookUiController(service))
                .setViewResolvers(new BookViewResolver()).build());
    }

    @Test
    void htmxRequestGetsBothFragmentsInOneResponse() {
        assertThat(uiMvc().get().uri("/ui/books").header("HX-Request", "true"))
                .hasStatusOk()
                .bodyText()
                .startsWith("<ul id=\"book-list\">")
                .contains("<p id=\"book-count\" hx-swap-oob=\"true\">2 books</p>")
                .doesNotContain("<html");
    }

    @Test
    void normalRequestGetsTheFullPageWithEscapedText() {
        assertThat(uiMvc().get().uri("/ui/books"))
                .hasStatusOk()
                .bodyText()
                .startsWith("<!DOCTYPE html>")
                .contains("Tom &amp; Jerry &lt;script&gt;");
    }

    @Test
    void urlHandlerFilterRedirectsTrailingSlash() {
        MockMvcTester mvc = MockMvcTester.create(MockMvcBuilders.standaloneSetup(new BookController(service))
                .addFilters(TrailingSlashSupport.filter()).build());
        assertThat(mvc.get().uri("/api/books/"))
                .hasStatus(HttpStatus.PERMANENT_REDIRECT)
                .hasHeader("Location", "/api/books");
        // The query must survive, or a filtered request silently turns into "give me everything".
        assertThat(mvc.get().uri("/api/books/?author=bloch&limit=1"))
                .hasStatus(HttpStatus.PERMANENT_REDIRECT)
                .hasHeader("Location", "/api/books?author=bloch&limit=1");
    }
}
