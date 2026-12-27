package unit;

import com.tutorials.springmvc5.catalog.Book;
import com.tutorials.springmvc5.negotiation.BookCsvHttpMessageConverter;
import com.tutorials.springmvc5.pathpattern.ShelfController;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.mock.http.MockHttpOutputMessage;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.test.web.servlet.setup.StandaloneMockMvcBuilder;
import org.springframework.web.util.pattern.PathPatternParser;

import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Unit tests for the CSV message converter (content negotiation) and the {@code {*path}}
 * PathPattern mapping.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CsvAndPathPatternTest {

    private final BookCsvHttpMessageConverter converter = new BookCsvHttpMessageConverter();

    /** The generic type List<Book>, captured with a super-type token. */
    private static final Type LIST_OF_BOOKS = new ParameterizedTypeReference<List<Book>>() { }.getType();

    @Test
    void writesOnlyListsOfBooksAsCsv() {
        Type listOfStrings = new ParameterizedTypeReference<List<String>>() { }.getType();
        assertThat(converter.canWrite(LIST_OF_BOOKS, List.class, BookCsvHttpMessageConverter.TEXT_CSV)).isTrue();
        assertThat(converter.canWrite(listOfStrings, List.class, BookCsvHttpMessageConverter.TEXT_CSV)).isFalse();
        assertThat(converter.canWrite(LIST_OF_BOOKS, List.class, MediaType.APPLICATION_JSON)).isFalse();
        assertThat(converter.canRead(LIST_OF_BOOKS, null, BookCsvHttpMessageConverter.TEXT_CSV)).isFalse();
    }

    @Test
    void quotesCellsThatContainCommasOrQuotes() throws Exception {
        MockHttpOutputMessage out = new MockHttpOutputMessage();
        converter.write(Arrays.asList(new Book(1L, "Patterns, \"Classic\"", "Gamma", "9780201633610", 1994)),
                LIST_OF_BOOKS, BookCsvHttpMessageConverter.TEXT_CSV, out);
        assertThat(out.getBodyAsString(StandardCharsets.UTF_8))
                .isEqualTo("id,title,author,isbn,year\n1,\"Patterns, \"\"Classic\"\"\",Gamma,9780201633610,1994\n");
    }

    @Test
    void quotesCellsThatContainLineBreaks() throws Exception {
        // RFC 4180 names CR as well as LF: an unquoted "\r" ends the row in many CSV readers.
        for (String title : Arrays.asList("Two\nlines", "Two\rlines")) {
            MockHttpOutputMessage out = new MockHttpOutputMessage();
            converter.write(Arrays.asList(new Book(1L, title, "Gamma", "9780201633610", 1994)),
                    LIST_OF_BOOKS, BookCsvHttpMessageConverter.TEXT_CSV, out);
            assertThat(out.getBodyAsString(StandardCharsets.UTF_8)).contains("1,\"" + title + "\",Gamma,");
        }
    }

    /** Standalone MockMvc can opt in to PathPatternParser as well (Spring 5.3+). */
    private static MockMvc shelfMvc() {
        StandaloneMockMvcBuilder builder = MockMvcBuilders.standaloneSetup(new ShelfController());
        builder.setPatternParser(new PathPatternParser()); // returns void in 5.3, so no chaining
        return builder.build();
    }

    @Test
    void captureAllPatternCollectsTheRemainingSegments() throws Exception {
        MockMvc mvc = shelfMvc();
        mvc.perform(get("/api/shelves/fiction/classics/russian"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.path").value("/fiction/classics/russian"))
                .andExpect(jsonPath("$.depth").value(3))
                .andExpect(jsonPath("$.segments[2]").value("russian"));
    }

    @Test
    void captureAllPatternAlsoMatchesTheRoot() throws Exception {
        MockMvc mvc = shelfMvc();
        mvc.perform(get("/api/shelves"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.depth").value(0));
    }
}
