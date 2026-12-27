package support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tutorials.springboot2.catalog.Book;
import com.tutorials.springboot2.catalog.BookRepository;
import com.tutorials.springboot2.catalog.BookResponse;
import com.tutorials.springboot2.catalog.BookService;
import com.tutorials.springboot2.catalog.InvalidBookException;
import com.tutorials.springboot2.databases.BookJdbcRepository;
import com.tutorials.springboot2.databases.BookRow;
import com.tutorials.springboot2.databases.DatabaseDemo;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import javax.persistence.EntityManagerFactory;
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
 * <p>Each test starts from an empty {@code books} table (deleted through JDBC, which works the same
 * everywhere), so the tests are independent and can be re-run against a database that keeps its data.
 * Titles are chosen to sort the same under case-sensitive and case-insensitive collations.
 *
 * @author Animesh Kumar Dubey
 */
public abstract class PersistenceContract {

    @Autowired
    protected BookRepository jpa;

    @Autowired
    protected BookJdbcRepository jdbc;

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
        jdbc.deleteAll();
    }

    @Test
    void bootConnectedToTheRightDatabaseAndHibernateDetectedItsDialect() {
        String product = jdbc.databaseProductName();
        String dialect = entityManagerFactory.unwrap(SessionFactoryImplementor.class).getJdbcServices()
                .getDialect().getClass().getSimpleName();
        switch (database()) {
            case "postgresql":
                assertThat(product).isEqualTo("PostgreSQL");
                assertThat(dialect).startsWith("PostgreSQL");
                break;
            case "mysql":
                assertThat(product).isEqualTo("MySQL");
                assertThat(dialect).startsWith("MySQL");
                break;
            case "oracle":
                assertThat(product).isEqualTo("Oracle");
                assertThat(dialect).startsWith("Oracle");
                break;
            case "sqlserver":
                assertThat(product).isEqualTo("Microsoft SQL Server");
                assertThat(dialect).startsWith("SQLServer");
                break;
            default:
                assertThat(product).isEqualTo("H2");
                assertThat(dialect).isEqualTo("H2Dialect");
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
    }

    @Test
    void jpqlAggregateIsZeroForAnEmptyTableAndSumsOtherwise() {
        assertThat(jpa.totalCopies()).isZero();

        jpa.save(new Book("9780000000301", "Alpha", "X", 2001, 2));
        jpa.save(new Book("9780000000302", "Bravo", "Y", 2001, 5));

        assertThat(jpa.totalCopies()).isEqualTo(7L);
    }

    @Test
    void totalCopiesMayExceedAnInt() {
        // SQL Server adds up INT columns as INT and fails above 2147483647; the other databases widen the sum.
        jpa.save(new Book("9780000000311", "Alpha", "X", 2001, Integer.MAX_VALUE));
        jpa.save(new Book("9780000000312", "Bravo", "Y", 2001, 1));

        assertThat(jpa.totalCopies()).isEqualTo(2147483648L);
        assertThat(jdbc.totalCopies()).isEqualTo(2147483648L);
    }

    @Test
    void textInAnyScriptIsStoredUnchangedUpToTheLongestTitle() {
        // A column that counts bytes (Oracle's default) or has a one-byte code page (SQL Server's) fails here.
        String mixed = "\u6771\u4eac \u0141\u00f3d\u017a \ud83d\udcda"; // Japanese, Polish and an emoji
        String longest = "\u6771".repeat(200);                     // BookRequest allows 200 characters
        jpa.save(new Book("9780000000321", mixed, "X", 2001, 1));
        jdbc.insert("9780000000322", longest, "Y", 2001, 1);

        assertThat(jdbc.findByIsbn("9780000000321").get().getTitle()).isEqualTo(mixed);
        assertThat(jpa.findByIsbn("9780000000322").get().getTitle()).isEqualTo(longest);
    }

    @Test
    void uniqueIsbnIsEnforcedByTheDatabaseForJpa() {
        jpa.saveAndFlush(new Book("9780000000401", "Alpha", "X", 2001, 1));

        assertThatThrownBy(() -> jpa.saveAndFlush(new Book("9780000000401", "Bravo", "Y", 2002, 1)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void jdbcInsertReturnsTheGeneratedKey() {
        long id = jdbc.insert("9780000000501", "Alpha", "X", 2001, 3);

        BookRow row = jdbc.findByIsbn("9780000000501").get();
        assertThat(row.getId()).isEqualTo(id);
        assertThat(row.getCopies()).isEqualTo(3);
        assertThat(jdbc.findByIsbn("9780000000000")).isEmpty();
    }

    @Test
    void jdbcQueriesFilterAndSortLikeTheJpaOnes() {
        jdbc.insert("9780000000601", "Zulu", "Ann Lee", 2001, 1);
        jdbc.insert("9780000000602", "Alpha", "ann lee", 2002, 2);
        jdbc.insert("9780000000603", "Mike", "Bob Stone", 2003, 4);

        assertThat(jdbc.findByAuthor("ANN LEE")).extracting(BookRow::getTitle).containsExactly("Alpha", "Zulu");
        assertThat(jdbc.findAll()).extracting(BookRow::getTitle).containsExactly("Alpha", "Mike", "Zulu");
        assertThat(jdbc.totalCopies()).isEqualTo(7L);
        assertThat(jdbc.count()).isEqualTo(3L);
    }

    @Test
    void eachStyleReadsWhatTheOtherWrote() {
        jpa.save(new Book("9780000000701", "Written By Jpa", "X", 2001, 1));
        jdbc.insert("9780000000702", "Written By Jdbc", "Y", 2002, 1);

        assertThat(jdbc.findByIsbn("9780000000701")).isPresent();
        assertThat(jpa.findByIsbn("9780000000702")).map(Book::getTitle).hasValue("Written By Jdbc");
    }

    @Test
    void jdbcUpdateIsSeenByTheNextJpaRead() {
        jpa.save(new Book("9780000000801", "Alpha", "X", 2001, 1));

        assertThat(jdbc.updateCopies("9780000000801", 9)).isTrue();

        assertThat(jpa.findByIsbn("9780000000801").get().getCopies()).isEqualTo(9);
        assertThat(jdbc.updateCopies("9780000000000", 9)).isFalse();
    }

    @Test
    void duplicateIsbnIsADuplicateKeyExceptionForJdbcOnEveryDatabase() {
        jdbc.insert("9780000000901", "Alpha", "X", 2001, 1);

        // Spring maps 23505 (H2, PostgreSQL), 1062 (MySQL), ORA-00001 and 2627 (SQL Server) to one type.
        assertThatThrownBy(() -> jdbc.insert("9780000000901", "Bravo", "Y", 2002, 1))
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void oneTransactionCoversJpaAndJdbcWork() {
        // Boot's JpaTransactionManager binds the JDBC connection too, so a rollback undoes both writes.
        transactions.executeWithoutResult(status -> {
            jpa.save(new Book("9780000001001", "Alpha", "X", 2001, 1));
            jdbc.insert("9780000001002", "Bravo", "Y", 2002, 1);
            assertThat(jdbc.count()).isEqualTo(2L); // visible inside the transaction
            status.setRollbackOnly();
        });

        assertThat(jdbc.count()).isZero();
    }

    @Test
    void serviceRulesWorkUnchangedOnThisDatabase() {
        String isbn = SampleBooks.isbn13("979300000001");
        String hyphenated = isbn.substring(0, 3) + "-" + isbn.substring(3);
        BookResponse created = service.create(SampleBooks.book(hyphenated, " Alpha ", "Ann Lee"));

        assertThat(jdbc.findByIsbn(isbn)).map(BookRow::getTitle).hasValue("Alpha");
        assertThat(service.get(created.getId()).getIsbn()).isEqualTo(isbn);
        assertThatThrownBy(() -> service.create(SampleBooks.book(isbn, "Again", "Ann Lee")))
                .isInstanceOf(InvalidBookException.class);
    }

    @Test
    void demoPrintsTheSameStepsOnEveryDatabase() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        new DatabaseDemo(jpa, jdbc, entityManagerFactory).demo(new PrintStream(bytes, true, "UTF-8"));
        List<String> lines = Arrays.asList(new String(bytes.toByteArray(), StandardCharsets.UTF_8).split("\n"));

        // Lines 1-2 name the database and dialect; every other line must match the H2 golden file.
        List<String> golden = Files.readAllLines(Paths.get("tests", "regression", "golden", "database-demo.txt"));
        assertThat(lines.subList(2, lines.size())).isEqualTo(golden.subList(2, golden.size()));
    }
}
