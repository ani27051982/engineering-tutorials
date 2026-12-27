package support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tutorials.springboot3.catalog.Book;
import com.tutorials.springboot3.catalog.BookRepository;
import com.tutorials.springboot3.catalog.BookResponse;
import com.tutorials.springboot3.catalog.BookService;
import com.tutorials.springboot3.catalog.InvalidBookException;
import com.tutorials.springboot3.databases.BookJdbcClientRepository;
import com.tutorials.springboot3.databases.BookJdbcTemplateRepository;
import com.tutorials.springboot3.databases.BookRow;
import com.tutorials.springboot3.databases.BookSqlRepository;
import com.tutorials.springboot3.databases.DatabaseDemo;
import com.tutorials.springboot3.jdbcclient.AuthorStats;
import com.tutorials.springboot3.jdbcclient.CatalogReportRepository;
import jakarta.persistence.EntityManagerFactory;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The persistence tests, written once and run twice: on H2 by {@code integration.PersistenceOnH2Test}
 * and on a real database by {@code integration.PersistenceOnDatabaseTest} ({@code make test-db DB=...}).
 * JUnit runs the {@code @Test} methods a subclass inherits, so both get exactly these checks.
 *
 * <p>The SQL tests run every step against both {@link BookJdbcClientRepository} and
 * {@link BookJdbcTemplateRepository}, which must behave identically. Each test starts from an empty
 * {@code books} table, so the tests can be re-run against a database that keeps its data. Titles
 * are chosen to sort the same under case-sensitive and case-insensitive collations.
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
    protected CatalogReportRepository reports;

    @Autowired
    protected BookService service;

    @Autowired
    protected TransactionTemplate transactions;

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
        // Hibernate 6 has one dialect per database that adapts to the server version it detects.
        switch (database()) {
            case "postgresql" -> assertThat(product + " " + dialect).isEqualTo("PostgreSQL PostgreSQLDialect");
            case "mysql" -> assertThat(product + " " + dialect).isEqualTo("MySQL MySQLDialect");
            case "oracle" -> assertThat(product + " " + dialect).isEqualTo("Oracle OracleDialect");
            case "sqlserver" -> assertThat(product + " " + dialect).isEqualTo("Microsoft SQL Server SQLServerDialect");
            default -> assertThat(product + " " + dialect).isEqualTo("H2 H2Dialect");
        }
    }

    @Test
    void jpaGetsTheIdFromTheIdentityColumn() {
        Book first = jpa.save(new Book("9780000000101", "Alpha", "Ann Lee", 2001, 1));
        Book second = jpa.save(new Book("9780000000102", "Bravo", "Ann Lee", 2002, 1));

        assertThat(first.getId()).isNotNull();
        assertThat(second.getId()).isGreaterThan(first.getId());
    }

    @Test
    void jpaDerivedQueryIgnoresCaseAndSortsByTitle() {
        jpa.save(new Book("9780000000201", "Zulu", "Ann Lee", 2001, 1));
        jpa.save(new Book("9780000000202", "Alpha", "ann lee", 2002, 1));
        jpa.save(new Book("9780000000203", "Other", "Bob Stone", 2003, 1));

        assertThat(jpa.findByAuthorIgnoreCaseOrderByTitleAsc("ANN LEE")).extracting(Book::getTitle)
                .containsExactly("Alpha", "Zulu");
        assertThat(jpa.findAllByOrderByTitleAsc()).extracting(Book::getTitle).containsExactly("Alpha", "Other", "Zulu");
    }

    @Test
    void textInAnyScriptIsStoredUnchangedUpToTheLongestTitle() {
        // A column that counts bytes (Oracle's default) or has a one-byte code page (SQL Server's) fails here.
        String mixed = "\u6771\u4eac \u0141\u00f3d\u017a \ud83d\udcda"; // Japanese, Polish and an emoji
        String longest = "\u6771".repeat(200);                     // BookRequest allows 200 characters
        jpa.save(new Book("9780000000321", mixed, "X", 2001, 1));
        jdbcClient.insert("9780000000322", longest, "Y", 2001, 1);

        assertThat(jdbcClient.findByIsbn("9780000000321").orElseThrow().title()).isEqualTo(mixed);
        assertThat(jpa.findByIsbn("9780000000322").orElseThrow().getTitle()).isEqualTo(longest);
    }

    @Test
    void uniqueIsbnIsEnforcedByTheDatabaseForJpa() {
        jpa.saveAndFlush(new Book("9780000000401", "Alpha", "X", 2001, 1));

        assertThatThrownBy(() -> jpa.saveAndFlush(new Book("9780000000401", "Bravo", "Y", 2002, 1)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void sqlInsertReturnsTheGeneratedKey() {
        forBothSqlRepositories(sql -> {
            long id = sql.insert("9780000000501", "Alpha", "X", 2001, 3);

            assertThat(sql.findByIsbn("9780000000501")).hasValue(new BookRow(id, "9780000000501", "Alpha", "X", 2001, 3));
            assertThat(sql.findByIsbn("9780000000000")).isEmpty();
        });
    }

    @Test
    void sqlQueriesFilterAndSortLikeTheJpaOnes() {
        forBothSqlRepositories(sql -> {
            sql.insert("9780000000601", "Zulu", "Ann Lee", 2001, 1);
            sql.insert("9780000000602", "Alpha", "ann lee", 2002, 2);
            sql.insert("9780000000603", "Mike", "Bob Stone", 2003, 4);

            assertThat(sql.findByAuthor("ANN LEE")).extracting(BookRow::title).containsExactly("Alpha", "Zulu");
            assertThat(sql.findAll()).extracting(BookRow::title).containsExactly("Alpha", "Mike", "Zulu");
            assertThat(sql.count()).isEqualTo(3L);
        });
    }

    @Test
    void sqlUpdateAndDeleteReportWhetherARowMatched() {
        forBothSqlRepositories(sql -> {
            sql.insert("9780000000701", "Alpha", "X", 2001, 1);

            assertThat(sql.updateCopies("9780000000701", 9)).isTrue();
            assertThat(sql.updateCopies("9780000000000", 9)).isFalse();
            assertThat(jpa.findByIsbn("9780000000701").orElseThrow().getCopies()).isEqualTo(9);
            assertThat(sql.deleteByIsbn("9780000000701")).isTrue();
            assertThat(sql.deleteByIsbn("9780000000701")).isFalse();
        });
    }

    @Test
    void duplicateIsbnIsADuplicateKeyExceptionOnEveryDatabase() {
        forBothSqlRepositories(sql -> {
            sql.insert("9780000000801", "Alpha", "X", 2001, 1);

            // Spring maps 23505 (H2, PostgreSQL), 1062 (MySQL), ORA-00001 and 2627 (SQL Server) to one type.
            assertThatThrownBy(() -> sql.insert("9780000000801", "Bravo", "Y", 2002, 1))
                    .isInstanceOf(DuplicateKeyException.class);
        });
    }

    @Test
    void jdbcClientAndJdbcTemplateMapTheSameRowAndSeeJpaWrites() {
        Book saved = jpa.save(new Book("9780000000901", "Written By Jpa", "X", 2001, 4));
        long jdbcId = jdbcClient.insert("9780000000902", "Written By Jdbc", "Y", 2002, 1);

        assertThat(jdbcClient.findByIsbn("9780000000901")).hasValue(new BookRow(saved.getId(), "9780000000901", "Written By Jpa", "X", 2001, 4));
        assertThat(jdbcTemplate.findByIsbn("9780000000901")).isEqualTo(jdbcClient.findByIsbn("9780000000901"));
        assertThat(jpa.findById(jdbcId)).map(Book::getTitle).hasValue("Written By Jdbc");
    }

    @Test
    void jdbcClientReportRunsUnchangedOnThisDatabase() {
        jdbcClient.insert("9780000001001", "One", "Kim", 2001, 2);
        jdbcClient.insert("9780000001002", "Two", "Kim", 2002, 3);
        jdbcClient.insert("9780000001003", "Solo", "Lee", 2003, 9);

        // count(*) and sum() have a different SQL type on each database; the record mapping converts them.
        assertThat(reports.byAuthor(1)).containsExactly(new AuthorStats("Lee", 1, 9), new AuthorStats("Kim", 2, 5));
        assertThat(reports.byAuthor(2)).containsExactly(new AuthorStats("Kim", 2, 5));
    }

    @Test
    void reportedCopiesMayExceedAnInt() {
        // SQL Server adds up INT columns as INT and fails above 2147483647; the other databases widen the sum.
        jdbcClient.insert("9780000001011", "One", "Kim", 2001, Integer.MAX_VALUE);
        jdbcClient.insert("9780000001012", "Two", "Kim", 2002, 1);

        assertThat(reports.byAuthor(1)).containsExactly(new AuthorStats("Kim", 2, 2147483648L));
    }

    @Test
    void oneTransactionCoversJpaAndJdbcWork() {
        // Boot's JpaTransactionManager binds the JDBC connection too, so a rollback undoes all three writes.
        transactions.executeWithoutResult(status -> {
            jpa.save(new Book("9780000001101", "Alpha", "X", 2001, 1));
            jdbcClient.insert("9780000001102", "Bravo", "Y", 2002, 1);
            jdbcTemplate.insert("9780000001103", "Charlie", "Z", 2003, 1);
            assertThat(jdbcClient.count()).isEqualTo(3L); // visible inside the transaction
            status.setRollbackOnly();
        });

        assertThat(jdbcClient.count()).isZero();
    }

    @Test
    void serviceRulesWorkUnchangedOnThisDatabase() {
        String isbn = SampleBooks.isbn13("979300000001");
        String hyphenated = isbn.substring(0, 3) + "-" + isbn.substring(3);
        BookResponse created = service.create(SampleBooks.book(hyphenated, " Alpha ", "Ann Lee"));

        assertThat(jdbcClient.findByIsbn(isbn)).map(BookRow::title).hasValue("Alpha");
        assertThat(service.get(created.id()).isbn()).isEqualTo(isbn);
        assertThatThrownBy(() -> service.create(SampleBooks.book(isbn, "Again", "Ann Lee")))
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
