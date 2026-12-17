package regression;

import com.tutorials.springmvc5.catalog.BookRepository;
import com.tutorials.springmvc5.catalog.CatalogConfig;
import com.tutorials.springmvc5.catalog.InMemoryBookRepository;
import com.tutorials.springmvc5.database.Database;
import com.tutorials.springmvc5.database.RepositoryDemo;
import com.tutorials.springmvc5.database.StorageProfiles;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import support.EmbeddedTomcat;
import support.Golden;
import support.Http;
import support.ProfiledServer;

import javax.sql.DataSource;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.UnsupportedEncodingException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regression tests for the database examples, all on H2 (no server needed):
 * <ul>
 *   <li>golden demo output of the three repository styles and of the {@link Database} table;</li>
 *   <li>the HTTP API with the jdbc and jpa profiles must answer byte for byte what the in-memory
 *       app answers: the SAME golden files as {@code GoldenResponsesTest};</li>
 *   <li>named pins for easy-to-break details.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class DatabaseRegressionTest {

    static String demoOutput(String profile, Database database) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (PrintStream out = new PrintStream(bytes, true, "UTF-8")) {
            RepositoryDemo.run(out, profile, database);
            return bytes.toString("UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {StorageProfiles.MEMORY, StorageProfiles.JDBC, StorageProfiles.JPA})
    void repositoryDemo(String profile) {
        Golden.assertMatches("repository-" + profile + ".txt", demoOutput(profile, Database.H2));
    }

    @Test
    void databaseSettingsTable() throws UnsupportedEncodingException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Database.demo(new PrintStream(bytes, true, "UTF-8"));
        Golden.assertMatches("database-settings.txt", bytes.toString("UTF-8"));
    }

    @ParameterizedTest
    @ValueSource(strings = {StorageProfiles.JDBC, StorageProfiles.JPA})
    void theHttpApiAnswersExactlyAsWithTheInMemoryStore(String profile) {
        Http http = new Http();
        try (EmbeddedTomcat server = ProfiledServer.start(profile, Database.H2)) {
            Golden.assertJson("books-list", http.get(server.url("/api/books")).getBody());
            Golden.assertJson("book-1", http.get(server.url("/api/books/1")).getBody());
            Golden.assertJson("error-not-found", http.get(server.url("/api/books/99")).getBody());
            Golden.assertMatches("books.csv", http.get(server.url("/api/books"), "text/csv").getBody());
            Golden.assertJson("fn-books-limit-2", http.get(server.url("/fn/books?limit=2")).getBody());
        }
    }

    @Test
    void withoutAProfileTheInMemoryStoreIsUsedAndNoDataSourceExists() {
        try (AnnotationConfigApplicationContext context =
                     new AnnotationConfigApplicationContext(CatalogConfig.class)) {
            assertThat(context.getBean(BookRepository.class)).isInstanceOf(InMemoryBookRepository.class);
            assertThat(context.getBeanNamesForType(DataSource.class)).isEmpty();
        }
    }

    @Test
    void jdbcAndJpaCreateTheSameColumns() {
        assertThat(columns(StorageProfiles.JPA)).isEqualTo(columns(StorageProfiles.JDBC))
                .containsExactly("AUTHOR", "ID", "ISBN", "PUBLISHED_YEAR", "TITLE");
    }

    private static List<String> columns(String profile) {
        try (AnnotationConfigApplicationContext context = RepositoryDemo.start(profile, Database.H2)) {
            return new JdbcTemplate(context.getBean(DataSource.class)).queryForList(
                    "SELECT column_name FROM information_schema.columns WHERE table_name = 'BOOKS' ORDER BY column_name",
                    String.class);
        }
    }
}
