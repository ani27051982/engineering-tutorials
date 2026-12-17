package database;

import com.tutorials.springmvc5.database.Database;
import com.tutorials.springmvc5.database.RepositoryDemo;
import com.tutorials.springmvc5.database.StorageProfiles;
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

import javax.persistence.EntityManagerFactory;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.UnsupportedEncodingException;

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
    void theDemoPrintsWhatItPrintsOnH2(String profile) throws UnsupportedEncodingException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        RepositoryDemo.run(new PrintStream(bytes, true, "UTF-8"), profile, DB);
        // Only the header names the database; every other line must be identical.
        Golden.assertMatches("repository-" + profile + ".txt",
                bytes.toString("UTF-8").replaceFirst(" on " + DB.key() + " \\(", " on h2 ("));
    }

    @ParameterizedTest
    @ValueSource(strings = {StorageProfiles.JDBC, StorageProfiles.JPA})
    void theHttpApiAnswersWithTheGoldenResponses(String profile) {
        Http http = new Http();
        try (EmbeddedTomcat server = ProfiledServer.start(profile, DB)) {
            Golden.assertJson("books-list", http.get(server.url("/api/books")).getBody());
            Golden.assertJson("error-not-found", http.get(server.url("/api/books/99")).getBody());
            Golden.assertMatches("books.csv", http.get(server.url("/api/books"), "text/csv").getBody());
            ResponseEntity<String> created = http.send(HttpMethod.POST, server.url("/api/books"),
                    "{\"title\":\"Design Patterns\",\"author\":\"Erich Gamma\",\"isbn\":\"9780201633610\",\"year\":1994}");
            assertThat(created.getStatusCodeValue()).isEqualTo(201);
            assertThat(created.getHeaders().getLocation()).hasPath("/api/books/4");
            ResponseEntity<String> duplicate = http.send(HttpMethod.POST, server.url("/api/books"),
                    "{\"title\":\"Copy\",\"author\":\"X\",\"isbn\":\"9780201633610\",\"year\":1994}");
            assertThat(duplicate.getStatusCodeValue()).isEqualTo(409);
            assertThat(http.delete(server.url("/api/books/4")).getStatusCodeValue()).isEqualTo(204);
        }
    }

    @Test
    void hibernateRunsWithTheDialectFromTheDatabaseEnum() {
        try (AnnotationConfigApplicationContext context = RepositoryDemo.start(StorageProfiles.JPA, DB)) {
            SessionFactoryImplementor sessionFactory = context.getBean(EntityManagerFactory.class)
                    .unwrap(SessionFactoryImplementor.class);
            assertThat(sessionFactory.getJdbcServices().getDialect().getClass().getName())
                    .isEqualTo(DB.hibernateDialect());
        }
    }
}
