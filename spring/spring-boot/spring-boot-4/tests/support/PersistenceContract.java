package support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

import com.tutorials.springboot4.catalog.Book;
import com.tutorials.springboot4.catalog.BookRepository;
import com.tutorials.springboot4.catalog.BookService;
import com.tutorials.springboot4.catalog.Genre;
import com.tutorials.springboot4.catalog.InvalidBookException;
import com.tutorials.springboot4.databases.BookJdbcClientRepository;
import com.tutorials.springboot4.databases.BookJdbcTemplateRepository;
import com.tutorials.springboot4.databases.BookRow;
import com.tutorials.springboot4.databases.BookSqlRepository;
import com.tutorials.springboot4.databases.DatabaseDemo;

import jakarta.persistence.EntityManagerFactory;

import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The persistence tests, written once and run twice: on H2 by {@code integration.PersistenceOnH2Test}
 * and on a real database by {@code integration.PersistenceOnDatabaseTest} ({@code make test-db DB=...}).
 * JUnit runs the {@code @Test} methods a subclass inherits, so both get exactly these checks.
 *
 * <p>The SQL tests run every step against both {@link BookJdbcClientRepository} and
 * {@link BookJdbcTemplateRepository}, which must behave identically. Each test starts from an empty
 * {@code books} table (the CatalogSeeder's rows included), so the tests can be re-run against a
 * database that keeps its data.
 *
 * @author Animesh Kumar Dubey
 */
public abstract class PersistenceContract {

    @Autowired
    protected BookRepository jpa;

    @Autowired
    protected BookJdbcClientRepository jdbcClient;

    @Autowired
    protected BookJdbcTemplateRepository jdbcTemplate;

    @Autowired
    protected BookService service;

    @Autowired
    protected JdbcTemplate rawJdbc;

    @Autowired
    protected PlatformTransactionManager transactionManager;

    @Autowired
    protected EntityManagerFactory entityManagerFactory;

    /** @return "h2", "postgresql", "mysql", "oracle" or "sqlserver" */
    protected abstract String database();

    @BeforeEach
    void emptyTable() {
        jdbcClient.deleteAll();
    }

    /** Runs {@code test} once per SQL repository, each time on an empty table, naming the culprit on failure. */
    private void forBothSqlRepositories(Consumer<BookSqlRepository> test) {
        for (BookSqlRepository repository : List.of(jdbcClient, jdbcTemplate)) {
            repository.deleteAll();
            try {
                test.accept(repository);
            } catch (AssertionError | RuntimeException e) {
                throw new AssertionError(repository.getClass().getSimpleName() + ": " + e.getMessage(), e);
            }
        }
    }

    @Test
    void bootConnectedToTheRightDatabaseAndHibernateDetectedItsDialect() {
        String product = jdbcTemplate.databaseProductName();
        String dialect = entityManagerFactory.unwrap(SessionFactoryImplementor.class).getJdbcServices()
                .getDialect().getClass().getSimpleName();
        // One dialect per database, which adapts to the server version it detects.
        String expected = switch (database()) {
            case "postgresql" -> "PostgreSQL PostgreSQLDialect";
            case "mysql" -> "MySQL MySQLDialect";
            case "oracle" -> "Oracle OracleDialect";
            case "sqlserver" -> "Microsoft SQL Server SQLServerDialect";
            default -> "H2 H2Dialect";
        };
        assertThat(product + " " + dialect).isEqualTo(expected);
    }

    @Test
    void jpaGetsTheIdFromTheIdentityColumn() {
        Book first = jpa.save(new Book("9780000000101", "Alpha", null, "Ann Lee", 2001, Genre.FICTION));
        Book second = jpa.save(new Book("9780000000102", "Bravo", null, "Ann Lee", 2002, Genre.FICTION));

        assertThat(first.getId()).isNotNull();
        assertThat(second.getId()).isGreaterThan(first.getId());
    }

    @Test
    void jpaStoresTheEnumByNameAndFiltersOnIt() {
        jpa.save(new Book("9780000000201", "B", null, "X", 2001, Genre.HISTORY));
        jpa.save(new Book("9780000000202", "A", null, "Y", 2002, Genre.FICTION));
        jpa.save(new Book("9780000000203", "C", null, "Z", 2003, Genre.HISTORY));

        assertThat(jpa.findByGenreOrderById(Genre.HISTORY)).extracting(Book::getTitle).containsExactly("B", "C");
        assertThat(rawJdbc.queryForObject("select genre from books where isbn = ?", String.class, "9780000000201"))
                .isEqualTo("HISTORY");
    }

    @Test
    void textInAnyScriptIsStoredUnchangedUpToTheLongestTitle() {
        // A column that counts bytes (Oracle's default) or has a one-byte code page (SQL Server's) fails here.
        String mixed = "\u6771\u4eac \u0141\u00f3d\u017a \ud83d\udcda"; // Japanese, Polish and an emoji
        String longest = "\u6771".repeat(255);                     // as many characters as the column allows
        jpa.save(new Book("9780000000321", mixed, longest, "X", 2001, Genre.HISTORY));
        jdbcClient.insert("9780000000322", longest, mixed, "Y", 2001, Genre.HISTORY);

        BookRow viaJdbc = jdbcClient.findByIsbn("9780000000321").orElseThrow();
        assertThat(viaJdbc.title()).isEqualTo(mixed);
        assertThat(viaJdbc.subtitle()).isEqualTo(longest);
        Book viaJpa = jpa.findByIsbn("9780000000322").orElseThrow();
        assertThat(viaJpa.getTitle()).isEqualTo(longest);
        assertThat(viaJpa.getSubtitle()).isEqualTo(mixed);
    }

    @Test
    void uniqueIsbnIsEnforcedByTheDatabaseForJpa() {
        jpa.saveAndFlush(new Book("9780000000401", "Alpha", null, "X", 2001, Genre.FICTION));

        assertThatThrownBy(() -> jpa.saveAndFlush(new Book("9780000000401", "Bravo", null, "Y", 2002, Genre.FICTION)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void sqlInsertReturnsTheGeneratedKeyAndKeepsANullSubtitle() {
        forBothSqlRepositories(sql -> {
            long id = sql.insert("9780000000501", "Alpha", null, "X", 2001, Genre.SOFTWARE);

            assertThat(sql.findByIsbn("9780000000501"))
                    .hasValue(new BookRow(id, "9780000000501", "Alpha", null, "X", 2001, Genre.SOFTWARE));
            assertThat(sql.findByIsbn("9780000000000")).isEmpty();
        });
    }

    @Test
    void sqlQueriesFilterByGenreAndOrderById() {
        forBothSqlRepositories(sql -> {
            sql.insert("9780000000601", "B", null, "X", 2001, Genre.HISTORY);
            sql.insert("9780000000602", "A", "Sub", "Y", 2002, Genre.FICTION);
            sql.insert("9780000000603", "C", null, "Z", 2003, Genre.HISTORY);

            assertThat(sql.findByGenre(Genre.HISTORY)).extracting(BookRow::title).containsExactly("B", "C");
            assertThat(sql.findAll()).extracting(BookRow::title).containsExactly("B", "A", "C");
            assertThat(sql.count()).isEqualTo(3L);
        });
    }

    @Test
    void sqlUpdateIsSeenByJpaAndDeleteReportsWhetherARowMatched() {
        forBothSqlRepositories(sql -> {
            sql.insert("9780000000701", "Alpha", null, "X", 2001, Genre.FICTION);

            assertThat(sql.updateSubtitle("9780000000701", "A Subtitle")).isTrue();
            assertThat(sql.updateSubtitle("9780000000000", "A Subtitle")).isFalse();
            assertThat(jpa.findByIsbn("9780000000701").orElseThrow().getSubtitle()).isEqualTo("A Subtitle");
            assertThat(sql.deleteByIsbn("9780000000701")).isTrue();
            assertThat(sql.deleteByIsbn("9780000000701")).isFalse();
        });
    }

    @Test
    void anEmptyStringIsStoredAsNullOnOracleOnly() {
        // The classic portability trap: Oracle treats '' as NULL, every other database keeps it.
        // BookService.add() turns a blank subtitle into null, so the app behaves the same everywhere.
        forBothSqlRepositories(sql -> {
            sql.insert("9780000000751", "Alpha", "", "X", 2001, Genre.FICTION);

            String stored = sql.findByIsbn("9780000000751").orElseThrow().subtitle();
            if (database().equals("oracle")) {
                assertThat(stored).isNull();
            } else {
                assertThat(stored).isEmpty();
            }
        });
    }

    @Test
    void duplicateIsbnIsADuplicateKeyExceptionOnEveryDatabase() {
        forBothSqlRepositories(sql -> {
            sql.insert("9780000000801", "Alpha", null, "X", 2001, Genre.FICTION);

            // Spring maps 23505 (H2, PostgreSQL), 1062 (MySQL), ORA-00001 and 2627 (SQL Server) to one type.
            assertThatThrownBy(() -> sql.insert("9780000000801", "Bravo", null, "Y", 2002, Genre.FICTION))
                    .isInstanceOf(DuplicateKeyException.class);
        });
    }

    @Test
    void jdbcClientAndJdbcTemplateMapTheSameRowAndSeeJpaWrites() {
        Book saved = jpa.save(new Book("9780000000901", "Written By Jpa", "Sub", "X", 2001, Genre.HISTORY));
        long jdbcId = jdbcClient.insert("9780000000902", "Written By Jdbc", null, "Y", 2002, Genre.FICTION);

        assertThat(jdbcClient.findByIsbn("9780000000901"))
                .hasValue(new BookRow(saved.getId(), "9780000000901", "Written By Jpa", "Sub", "X", 2001, Genre.HISTORY));
        assertThat(jdbcTemplate.findByIsbn("9780000000901")).isEqualTo(jdbcClient.findByIsbn("9780000000901"));
        assertThat(jpa.findById(jdbcId)).map(Book::getTitle).hasValue("Written By Jdbc");
    }

    @Test
    void oneTransactionCoversJpaAndJdbcWork() {
        // Boot's JpaTransactionManager binds the JDBC connection too, so a rollback undoes all three writes.
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jpa.save(new Book("9780000001101", "Alpha", null, "X", 2001, Genre.FICTION));
            jdbcClient.insert("9780000001102", "Bravo", null, "Y", 2002, Genre.FICTION);
            jdbcTemplate.insert("9780000001103", "Charlie", null, "Z", 2003, Genre.FICTION);
            assertThat(jdbcClient.count()).isEqualTo(3L); // visible inside the transaction
            status.setRollbackOnly();
        });

        assertThat(jdbcClient.count()).isZero();
    }

    @Test
    void serviceRulesWorkUnchangedOnThisDatabase() {
        Book added = service.add("9780000001201", " Alpha ", "  ", "Ann Lee", 2001, Genre.SOFTWARE);

        assertThat(jdbcClient.findByIsbn("9780000001201")).map(BookRow::subtitle).isEmpty(); // blank became NULL
        assertThat(service.get(added.getId()).getTitle()).isEqualTo("Alpha");
        assertThatThrownBy(() -> service.add("9780000001201", "Again", null, "Ann Lee", 2001, Genre.SOFTWARE))
                .isInstanceOf(InvalidBookException.class);
    }

    @Test
    void demoPrintsTheSameStepsOnEveryDatabase() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        new DatabaseDemo(jpa, jdbcClient, jdbcTemplate, entityManagerFactory).demo(new PrintStream(bytes, true, StandardCharsets.UTF_8));
        List<String> lines = bytes.toString(StandardCharsets.UTF_8).lines().toList();

        // Lines 1-2 name the database and dialect; every other line must match the H2 golden file.
        List<String> golden = Files.readAllLines(Path.of("tests", "regression", "golden", "database-demo.txt"));
        assertThat(lines.subList(2, lines.size())).isEqualTo(golden.subList(2, golden.size()));
    }
}
