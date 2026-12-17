package regression;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import javax.sql.DataSource;

import com.tutorials.springmvc7.catalog.BookRepository;
import com.tutorials.springmvc7.catalog.BookStore;
import com.tutorials.springmvc7.catalog.CatalogConfig;
import com.tutorials.springmvc7.database.Database;
import com.tutorials.springmvc7.database.RepositoryDemo;
import com.tutorials.springmvc7.database.StorageProfiles;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

import support.CatalogServer;
import support.Golden;
import support.GoldenReplay;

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
        RepositoryDemo.run(new PrintStream(bytes, true, StandardCharsets.UTF_8), profile, database);
        return bytes.toString(StandardCharsets.UTF_8);
    }

    @ParameterizedTest
    @ValueSource(strings = {StorageProfiles.MEMORY, StorageProfiles.JDBC, StorageProfiles.JPA})
    void repositoryDemo(String profile) {
        Golden.assertMatches("repository-" + profile + ".txt", demoOutput(profile, Database.H2));
    }

    @Test
    void databaseSettingsTable() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Database.demo(new PrintStream(bytes, true, StandardCharsets.UTF_8));
        Golden.assertMatches("database-settings.txt", bytes.toString(StandardCharsets.UTF_8));
    }

    @ParameterizedTest
    @ValueSource(strings = {StorageProfiles.JDBC, StorageProfiles.JPA})
    void theHttpApiAnswersExactlyAsWithTheInMemoryStore(String profile) {
        try (CatalogServer server = CatalogServer.start(profile, Database.H2)) {
            GoldenReplay.assertReadOnlyResponses(server);
        }
    }

    @Test
    void withoutAProfileTheInMemoryStoreIsUsedAndNoDataSourceExists() {
        try (AnnotationConfigApplicationContext context =
                     new AnnotationConfigApplicationContext(CatalogConfig.class)) {
            assertThat(context.getBean(BookStore.class)).isInstanceOf(BookRepository.class);
            assertThat(context.getBeanNamesForType(DataSource.class)).isEmpty();
        }
    }

    @Test
    void jdbcAndJpaCreateTheSameColumns() {
        // Plain Hibernate keeps field names as they are (addedOn); @Column(name = "added_on") makes
        // the JPA table match the hand-written one. Spring Boot would snake-case it for you.
        assertThat(columns(StorageProfiles.JPA)).isEqualTo(columns(StorageProfiles.JDBC)).containsExactly(
                "ADDED_ON", "AUTHOR", "GENRE", "ID", "ISBN", "PUBLISHED_YEAR", "SUBTITLE", "TITLE");
    }

    private static List<String> columns(String profile) {
        try (AnnotationConfigApplicationContext context = RepositoryDemo.start(profile, Database.H2)) {
            return new JdbcTemplate(context.getBean(DataSource.class)).queryForList(
                    "SELECT column_name FROM information_schema.columns WHERE table_name = 'BOOKS' ORDER BY column_name",
                    String.class);
        }
    }
}
