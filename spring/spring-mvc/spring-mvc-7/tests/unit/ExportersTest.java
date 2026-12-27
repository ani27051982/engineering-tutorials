package unit;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import com.tutorials.springmvc7.catalog.Book;
import com.tutorials.springmvc7.catalog.BookRepository;
import com.tutorials.springmvc7.catalog.BookService;
import com.tutorials.springmvc7.catalog.Genre;
import com.tutorials.springmvc7.registrar.BookExporter;
import com.tutorials.springmvc7.registrar.CsvExporter;
import com.tutorials.springmvc7.registrar.ExportService;
import com.tutorials.springmvc7.registrar.ExportersRegistrar;
import com.tutorials.springmvc7.registrar.MarkdownExporter;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;

/**
 * Unit tests of the exporters and of {@link ExportersRegistrar} applied programmatically to a
 * {@link GenericApplicationContext} (the registrar's second usage mode, besides {@code @Import}).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ExportersTest {

    private static final Book QUOTED = new Book(7, "9780000000001", "Hello, \"World\"", null, "A | B", 2001,
            Genre.FICTION, LocalDate.of(2024, 1, 1));

    /** CSV quotes fields with commas/quotes and doubles the quotes (RFC 4180). */
    @Test
    void csvQuotesSpecialCharacters() {
        assertThat(new CsvExporter().export(List.of(QUOTED)))
                .isEqualTo("id,isbn,title,author,year\n7,9780000000001,\"Hello, \"\"World\"\"\",A | B,2001\n");
    }

    /** Markdown escapes the pipes that would break the table. */
    @Test
    void markdownEscapesPipes() {
        assertThat(new MarkdownExporter("T").export(List.of(QUOTED)))
                .contains("| Hello, \"World\" | A \\| B | 2001 |");
    }

    /** A line break in a title must not end the row: quoted in CSV, a space in Markdown. */
    @Test
    void lineBreaksDoNotBreakTheRow() {
        for (String lineBreak : List.of("\n", "\r", "\r\n")) {
            Book book = new Book(7, "9780000000001", "Two" + lineBreak + "lines", null, "A", 2001, Genre.FICTION,
                    LocalDate.of(2024, 1, 1));
            assertThat(new CsvExporter().export(List.of(book))).contains("\"Two" + lineBreak + "lines\",A,2001");
            assertThat(new MarkdownExporter("T").export(List.of(book))).contains("| Two lines | A | 2001 |");
        }
    }

    /** With the property true, the registrar registers both exporters and the service. */
    @Test
    void registrarRegistersMarkdownWhenEnabled() {
        try (GenericApplicationContext context = contextWith(true)) {
            assertThat(context.getBeansOfType(BookExporter.class)).containsOnlyKeys("csvExporter", "markdownExporter");
            assertThat(context.getBean(ExportService.class).formats()).containsExactly("csv", "markdown");
        }
    }

    /** With the property false, the Markdown bean simply does not exist. */
    @Test
    void registrarSkipsMarkdownWhenDisabled() {
        try (GenericApplicationContext context = contextWith(false)) {
            assertThat(context.containsBean(ExportersRegistrar.MARKDOWN_BEAN)).isFalse();
            assertThat(context.getBean(ExportService.class).formats()).containsExactly("csv");
        }
    }

    /**
     * Builds a context the programmatic way: a BookService registered by hand, then the registrar.
     *
     * @param markdown value of catalog.export.markdown
     * @return the refreshed context (closed by the caller)
     */
    private static GenericApplicationContext contextWith(boolean markdown) {
        GenericApplicationContext context = new GenericApplicationContext();
        context.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("test", Map.of("catalog.export.markdown", String.valueOf(markdown))));
        context.registerBean(BookService.class, () -> new BookService(new BookRepository(), java.time.Clock.systemUTC()));
        context.register(new ExportersRegistrar()); // GenericApplicationContext.register(BeanRegistrar...)
        context.refresh();
        return context;
    }
}
