package com.tutorials.springmvc7.database.jdbc;

import java.sql.Types;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import com.tutorials.springmvc7.catalog.Book;
import com.tutorials.springmvc7.catalog.BookStore;
import com.tutorials.springmvc7.catalog.Genre;
import com.tutorials.springmvc7.database.Database;
import com.tutorials.springmvc7.database.RepositoryDemo;
import com.tutorials.springmvc7.database.StorageProfiles;

import org.springframework.dao.support.DataAccessUtils;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link BookStore} on Spring JDBC: you write the SQL, Spring runs it.
 *
 * <p>What Spring does for you: borrows a connection from the pool (or joins the one bound to the
 * current transaction), prepares the statement, binds the {@code :name} parameters, loops over
 * the {@code ResultSet}, closes everything, and turns {@code SQLException}s into the
 * {@code DataAccessException} hierarchy using each database's error codes (a unique-key
 * violation is a {@code DuplicateKeyException} on all five databases). What you do: the SQL and
 * the mapping between columns and {@link Book} ({@link #ROW_MAPPER}), including the types a
 * record component and a column do not share: an enum stored as text, a {@link LocalDate} as
 * a SQL {@code DATE}.
 *
 * <p>Compare with {@code jpa.JpaBookRepository}, which does the same with an entity and no SQL.
 *
 * @author Animesh Kumar Dubey
 */
// Class level: every method is a read-only transaction unless it says otherwise. Read-only lets
// the driver and the database skip work (and PostgreSQL / MySQL reject accidental writes).
@Transactional(readOnly = true)
public class JdbcBookRepository implements BookStore {

    /** Every query selects the same columns, so they are written once (a text block). */
    private static final String SELECT = """
            SELECT id, isbn, title, subtitle, author, published_year, genre, added_on
            FROM books""";

    /**
     * Column values to {@link Book}. Column labels are case-insensitive in JDBC (Oracle answers
     * "ID", the others "id"). {@code getObject(column, LocalDate.class)} is JDBC 4.2: no detour
     * through {@code java.sql.Date} and its time-zone surprises.
     */
    static final RowMapper<Book> ROW_MAPPER = (rs, rowNum) -> new Book(
            rs.getLong("id"),
            rs.getString("isbn"),
            rs.getString("title"),
            rs.getString("subtitle"),   // SQL NULL comes back as Java null
            rs.getString("author"),
            rs.getInt("published_year"),
            Genre.valueOf(rs.getString("genre")),
            Objects.requireNonNull(rs.getObject("added_on", LocalDate.class)));

    private final NamedParameterJdbcTemplate jdbc;

    /**
     * @param jdbc the template (shared, thread-safe)
     */
    public JdbcBookRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public Book save(Book book) {
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("isbn", book.isbn())
                .addValue("title", book.title())
                // The SQL type is given because the value may be null: with a bare null some
                // drivers (Oracle, DB2) cannot tell which type of NULL to send.
                .addValue("subtitle", book.subtitle(), Types.VARCHAR)
                .addValue("author", book.author())
                .addValue("year", book.year())
                .addValue("genre", book.genre().name())
                .addValue("addedOn", book.addedOn());
        // The database assigns the id (identity column). The KeyHolder receives it.
        KeyHolder keys = new GeneratedKeyHolder();
        // Naming the key column matters: PostgreSQL would otherwise return EVERY column of the
        // new row and Oracle its ROWID, and getKey() would fail or be wrong.
        jdbc.update("""
                INSERT INTO books (isbn, title, subtitle, author, published_year, genre, added_on)
                VALUES (:isbn, :title, :subtitle, :author, :year, :genre, :addedOn)""",
                params, keys, new String[] {"id"});
        // A Number, not a Long: Oracle returns BigDecimal for NUMBER(19).
        Number id = Objects.requireNonNull(keys.getKey(), "the database returned no generated id");
        return book.withId(id.longValue());
    }

    @Override
    public Optional<Book> findById(long id) {
        // Not queryForObject: it THROWS EmptyResultDataAccessException when no row matches.
        // DataAccessUtils.optionalResult (Spring 6.1) turns 0 or 1 rows into an Optional.
        return DataAccessUtils.optionalResult(
                jdbc.query(SELECT + " WHERE id = :id", new MapSqlParameterSource("id", id), ROW_MAPPER));
    }

    @Override
    public Optional<Book> findByIsbn(String isbn) {
        return DataAccessUtils.optionalResult(
                jdbc.query(SELECT + " WHERE isbn = :isbn", new MapSqlParameterSource("isbn", isbn), ROW_MAPPER));
    }

    @Override
    public List<Book> findAll() {
        // ORDER BY is required: without it SQL guarantees no order at all.
        return jdbc.query(SELECT + " ORDER BY id", ROW_MAPPER);
    }

    @Override
    public int count() {
        // COUNT(*) is BIGINT on some databases, NUMBER on Oracle: ask for an Integer and let
        // Spring convert. The template's own (non-named) API is reachable when there are no params.
        Integer count = jdbc.getJdbcTemplate().queryForObject("SELECT COUNT(*) FROM books", Integer.class);
        return count == null ? 0 : count;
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
