package database;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import com.tutorials.springmvc7.database.Database;
import com.tutorials.springmvc7.database.RepositoryDemo;
import com.tutorials.springmvc7.database.StorageProfiles;
import com.tutorials.springmvc7.versioning.ApiVersions;

import jakarta.persistence.EntityManagerFactory;

import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.MediaType;

import support.CatalogServer;
import support.DatabaseRepositoryContract;
import support.Golden;
import support.GoldenReplay;
import support.TestDatabase;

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
        try (CatalogServer server = CatalogServer.start(profile, DB)) {
            GoldenReplay.assertReadOnlyResponses(server);
            String book = """
                    {"isbn":"9780134757599","title":"Refactoring","authors":["Martin Fowler"],
                     "year":2018,"genre":"software"}""";
            server.client().post().uri("/api/books").header(ApiVersions.HEADER, "2.0")
                    .contentType(MediaType.APPLICATION_JSON).body(book).exchange()
                    .expectStatus().isCreated()
                    .expectHeader().valueEquals("Location", "/api/books/6");
            // Second time: the service sees the ISBN in the database and answers 400.
            server.client().post().uri("/api/books").header(ApiVersions.HEADER, "2.0")
                    .contentType(MediaType.APPLICATION_JSON).body(book).exchange()
                    .expectStatus().isBadRequest()
                    .expectBody().jsonPath("$.detail").isEqualTo("a book with isbn 9780134757599 already exists");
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
