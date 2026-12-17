package database;

import com.tutorials.springmvc6.database.Database;
import com.tutorials.springmvc6.database.RepositoryDemo;
import com.tutorials.springmvc6.database.StorageProfiles;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import support.DatabaseRepositoryContract;
import support.EmbeddedTomcat;
import support.Golden;
import support.Http;
import support.ProfiledServer;
import support.TestDatabase;

import jakarta.persistence.EntityManagerFactory;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Everything the H2 suites check, on a REAL database server: {@code make test-db DB=postgresql}
 * (or mysql, oracle, sqlserver; h2 works too). Skipped when {@code DB} is not set.
 *
 * <p>The expected outputs are the H2 golden files: the point of the repository abstraction is
 * that the database does not change what the application does.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("database")
@EnabledIf("support.TestDatabase#isSelected")
class RealDatabaseTest {

    private static final Database DB = TestDatabase.isSelected() ? TestDatabase.required() : Database.H2;

    /** The repository contract with JdbcTemplate on the chosen database. */
    @Nested
    class Jdbc extends DatabaseRepositoryContract {
        @Override
        protected String profile() {
            return StorageProfiles.JDBC;
        }

        @Override
        protected Database database() {
            return DB;
        }
    }

    /** The repository contract with JPA / Hibernate on the chosen database. */
    @Nested
    class Jpa extends DatabaseRepositoryContract {
        @Override
        protected String profile() {
            return StorageProfiles.JPA;
        }

        @Override
        protected Database database() {
            return DB;
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {StorageProfiles.JDBC, StorageProfiles.JPA})
    void theDemoPrintsWhatItPrintsOnH2(String profile) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        RepositoryDemo.run(new PrintStream(bytes, true, StandardCharsets.UTF_8), profile, DB);
        // Only the header names the database; every other line must be identical.
        Golden.assertMatches("repository-" + profile + ".txt",
                bytes.toString(StandardCharsets.UTF_8).replaceFirst(" on " + DB.key() + " \\(", " on h2 ("));
    }

    @ParameterizedTest
    @ValueSource(strings = {StorageProfiles.JDBC, StorageProfiles.JPA})
    void theHttpApiAnswersWithTheGoldenResponses(String profile) {
        try (EmbeddedTomcat server = ProfiledServer.start(profile, DB)) {
            Http http = new Http(server.url(""));
            Golden.assertJson("books-list", http.get("/api/books").getBody());
            Golden.assertJson("problem-not-found", http.get("/api/books/99").getBody());
            Golden.assertJson("search-sorted-by-title", http.get("/api/books/search?years.from=2000&sort=TITLE").getBody());
            Golden.assertJson("catalog-summary", http.get("/api/catalog/summary").getBody());
            ResponseEntity<String> created = http.send(HttpMethod.POST, "/api/books",
                    "{\"title\":\"Design Patterns\",\"author\":\"Erich Gamma\",\"isbn\":\"9780201633610\",\"year\":1994}");
            assertThat(created.getStatusCode().value()).isEqualTo(201);
            assertThat(created.getHeaders().getLocation()).hasPath("/api/books/4");
            ResponseEntity<String> duplicate = http.send(HttpMethod.POST, "/api/books",
                    "{\"title\":\"Copy\",\"author\":\"X\",\"isbn\":\"9780201633610\",\"year\":1994}");
            assertThat(duplicate.getStatusCode().value()).isEqualTo(409);
        }
    }

    @Test
    void hibernateDetectsTheDialectListedInTheDatabaseEnum() {
        try (AnnotationConfigApplicationContext context = RepositoryDemo.start(StorageProfiles.JPA, DB)) {
            SessionFactoryImplementor sessionFactory = context.getBean(EntityManagerFactory.class)
                    .unwrap(SessionFactoryImplementor.class);
            assertThat(sessionFactory.getJdbcServices().getDialect().getClass().getName())
                    .isEqualTo(DB.hibernateDialect());
        }
    }
}
