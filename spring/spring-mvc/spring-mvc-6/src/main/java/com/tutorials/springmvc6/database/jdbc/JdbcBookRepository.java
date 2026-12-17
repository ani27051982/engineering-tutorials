package com.tutorials.springmvc6.database.jdbc;

import com.tutorials.springmvc6.catalog.Book;
import com.tutorials.springmvc6.catalog.BookNotFoundException;
import com.tutorials.springmvc6.catalog.BookStore;
import com.tutorials.springmvc6.database.Database;
import com.tutorials.springmvc6.database.RepositoryDemo;
import com.tutorials.springmvc6.database.StorageProfiles;
import org.springframework.dao.support.DataAccessUtils;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * {@link BookStore} on Spring JDBC: you write the SQL, Spring runs it.
 *
 * <p>What Spring does for you: borrows a connection from the pool (or joins the one bound to the
 * current transaction), prepares the statement, binds the {@code :name} parameters, loops over
 * the {@code ResultSet}, closes everything, and turns {@code SQLException}s into the
 * {@code DataAccessException} hierarchy using each database's error codes (a unique-key
 * violation is a {@code DuplicateKeyException} on all five databases). What you do: the SQL and
 * the mapping between columns and {@link Book} ({@link #ROW_MAPPER}).
 *
 * <p>Compare with {@code jpa.JpaBookRepository}, which does the same with an entity and no SQL.
 *
 * @author Animesh Kumar Dubey
 */
// Class level: every method is a read-only transaction unless it says otherwise. Read-only lets
// the driver and the database skip work (and PostgreSQL / MySQL reject accidental writes).
@Transactional(readOnly = true)
public class JdbcBookRepository implements BookStore {

    /** Every query selects the same columns, so they are written once. */
    private static final String SELECT = "SELECT id, title, author, isbn, published_year FROM books";

    /**
     * Column values to {@link Book}. Stateless, so one shared instance. Column labels are
     * case-insensitive in JDBC: Oracle answers "ID", the others "id", both work.
     */
    static final RowMapper<Book> ROW_MAPPER = (rs, rowNum) -> new Book(
            rs.getLong("id"),
            rs.getString("title"),
            rs.getString("author"),
            rs.getString("isbn"),
            rs.getInt("published_year"));

    private final NamedParameterJdbcTemplate jdbc;

    /**
     * @param jdbc the template (shared, thread-safe)
     */
    public JdbcBookRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<Book> findAll() {
        // ORDER BY is required: without it SQL guarantees no order at all.
        return jdbc.query(SELECT + " ORDER BY id", ROW_MAPPER);
    }

    @Override
    public Optional<Book> findById(long id) {
        // Not queryForObject: it THROWS EmptyResultDataAccessException when no row matches, and
        // "not found" is not an error here. DataAccessUtils.optionalResult (Spring 6.1) turns a
        // list of 0 or 1 rows into an Optional (and still fails on 2+, which would be a bug).
        return DataAccessUtils.optionalResult(
                jdbc.query(SELECT + " WHERE id = :id", new MapSqlParameterSource("id", id), ROW_MAPPER));
    }

    @Override
    public Optional<Book> findByIsbn(String isbn) {
        return DataAccessUtils.optionalResult(jdbc.query(SELECT + " WHERE isbn = :isbn",
                new MapSqlParameterSource("isbn", Book.canonicalIsbn(isbn)), ROW_MAPPER));
    }

    @Override
    @Transactional
    public Book save(Book book) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("title", book.title())
                .addValue("author", book.author())
                .addValue("isbn", book.isbn())
                .addValue("year", book.year());
        if (book.id() == null) {
            // The database assigns the id (identity column). The KeyHolder receives it.
            KeyHolder keys = new GeneratedKeyHolder();
            // Naming the key column matters: PostgreSQL would otherwise return EVERY column of the
            // new row and Oracle its ROWID, and getKey() would fail or be wrong.
            jdbc.update("""
                    INSERT INTO books (title, author, isbn, published_year)
                    VALUES (:title, :author, :isbn, :year)""", params, keys, new String[] {"id"});
            // A Number, not a Long: Oracle returns BigDecimal for NUMBER(19).
            Number id = Objects.requireNonNull(keys.getKey(), "the database returned no generated id");
            return book.withId(id.longValue());
        }
        int updated = jdbc.update("""
                UPDATE books SET title = :title, author = :author, isbn = :isbn, published_year = :year
                WHERE id = :id""", params.addValue("id", book.id()));
        if (updated == 0) {
            // The in-memory store would insert here; a database owns its ids, so this is an error.
            throw new BookNotFoundException(book.id());
        }
        return book;
    }

    @Override
    @Transactional
    public boolean deleteById(long id) {
        // update() returns the number of rows affected: 1 when a book was deleted, 0 otherwise.
        return jdbc.update("DELETE FROM books WHERE id = :id", new MapSqlParameterSource("id", id)) > 0;
    }

    /**
     * Runs the repository demo with profile {@code jdbc} on the database chosen with
     * {@code DB} (H2 when unset), for example {@code DB=postgresql}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        RepositoryDemo.run(System.out, StorageProfiles.JDBC, Database.selected());
    }
}
