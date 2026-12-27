package com.tutorials.springboot2.databases;

import java.sql.PreparedStatement;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.support.DataAccessUtils;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * The {@code books} table through plain SQL and {@link JdbcTemplate}, next to the Spring Data JPA
 * repository {@code catalog.BookRepository} that maps the same table with Hibernate.
 *
 * <p>Boot creates the {@code JdbcTemplate} for us ({@code JdbcTemplateAutoConfiguration}) from the
 * one auto-configured {@code DataSource}, so it shares the Hikari pool and, inside a
 * {@code @Transactional} method, even the connection and transaction that JPA uses: Boot's
 * {@code JpaTransactionManager} exposes its JDBC connection to {@code JdbcTemplate}.
 *
 * <p>What JdbcTemplate does for you: opens and closes connections, binds {@code ?} parameters,
 * iterates the {@code ResultSet}, and translates each vendor's error code into Spring's
 * {@code DataAccessException} hierarchy (a duplicate key is a {@code DuplicateKeyException} on H2,
 * PostgreSQL, MySQL, Oracle and SQL Server alike). What it does not do: write the SQL, map rows
 * (you pass a {@link RowMapper}) or track changes (no dirty checking: an update is an UPDATE).
 *
 * <p>The SQL below is deliberately plain ANSI SQL, so the same strings run on all five databases.
 *
 * @author Animesh Kumar Dubey
 */
@Repository
public class BookJdbcRepository {

    /** Columns in a fixed order, shared by every SELECT so the RowMapper can rely on the names. */
    private static final String COLUMNS = "id, isbn, title, author, published_year, copies";

    /**
     * Maps one row. Column labels are read by name; JDBC drivers match them case-insensitively,
     * which matters on Oracle, where unquoted identifiers come back in upper case (ID, ISBN...).
     */
    private static final RowMapper<BookRow> ROW_MAPPER = (rs, rowNum) -> new BookRow(
            rs.getLong("id"), rs.getString("isbn"), rs.getString("title"), rs.getString("author"),
            rs.getInt("published_year"), rs.getInt("copies"));

    private final JdbcTemplate jdbc;

    /**
     * @param jdbc auto-configured by Boot from the application's DataSource
     */
    public BookJdbcRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Inserts a row and returns the id the database generated (an identity column on every database).
     *
     * <p>Gotcha: name the key column. With {@code Statement.RETURN_GENERATED_KEYS} PostgreSQL returns
     * every column of the new row (so {@code getKey()} fails with "more than one key") and Oracle
     * returns the ROWID. Asking for {@code "id"} works everywhere; keep it lower case, because the
     * PostgreSQL driver quotes the name it is given.
     *
     * @param isbn          normalised ISBN
     * @param title         title
     * @param author        author
     * @param publishedYear year of publication
     * @param copies        copies owned
     * @return the generated id
     */
    public long insert(String isbn, String title, String author, int publishedYear, int copies) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    "insert into books (isbn, title, author, published_year, copies) values (?, ?, ?, ?, ?)",
                    new String[] {"id"});
            statement.setString(1, isbn);
            statement.setString(2, title);
            statement.setString(3, author);
            statement.setInt(4, publishedYear);
            statement.setInt(5, copies);
            return statement;
        }, keys);
        // Number, not Long: SQL Server and Oracle hand back a BigDecimal, MySQL a BigInteger.
        return keys.getKey().longValue();
    }

    /**
     * @param isbn normalised ISBN
     * @return the row, or empty when unknown
     */
    public Optional<BookRow> findByIsbn(String isbn) {
        // query() + singleResult instead of queryForObject(), which throws on "no rows".
        List<BookRow> rows = jdbc.query("select " + COLUMNS + " from books where isbn = ?", ROW_MAPPER, isbn);
        return Optional.ofNullable(DataAccessUtils.singleResult(rows));
    }

    /**
     * @param author author name in any case
     * @return the author's books sorted by title
     */
    public List<BookRow> findByAuthor(String author) {
        // lower() on both sides: the same answer on case-sensitive (PostgreSQL, Oracle, H2) and
        // case-insensitive (MySQL, SQL Server default collations) databases.
        return jdbc.query("select " + COLUMNS + " from books where lower(author) = lower(?) order by title",
                ROW_MAPPER, author);
    }

    /** @return every row sorted by title */
    public List<BookRow> findAll() {
        return jdbc.query("select " + COLUMNS + " from books order by title", ROW_MAPPER);
    }

    /**
     * @param isbn   normalised ISBN
     * @param copies new number of copies
     * @return {@code true} when a row was updated
     */
    public boolean updateCopies(String isbn, int copies) {
        return jdbc.update("update books set copies = ? where isbn = ?", copies, isbn) == 1;
    }

    /** @return total copies over all rows, 0 for an empty table */
    public long totalCopies() {
        // coalesce: SUM over no rows is NULL in SQL. Number: the type of SUM differs per database.
        // cast: SQL Server's SUM of an INT column is an INT and fails above 2147483647.
        Number total = jdbc.queryForObject("select coalesce(sum(cast(copies as decimal(19))), 0) from books", Number.class);
        return total.longValue();
    }

    /** @return number of rows */
    public long count() {
        return jdbc.queryForObject("select count(*) from books", Number.class).longValue();
    }

    /**
     * @param isbn normalised ISBN
     * @return {@code true} when a row was deleted
     */
    public boolean deleteByIsbn(String isbn) {
        return jdbc.update("delete from books where isbn = ?", isbn) == 1;
    }

    /** Empties the table (tests and the demo use it to start from a known state). */
    public void deleteAll() {
        jdbc.update("delete from books");
    }

    /**
     * Asks the JDBC driver which database it is talking to. {@link ConnectionCallback} hands us the
     * raw connection for anything JdbcTemplate has no method for.
     *
     * @return the product name, e.g. "H2", "PostgreSQL", "MySQL", "Oracle", "Microsoft SQL Server"
     */
    public String databaseProductName() {
        return jdbc.execute((ConnectionCallback<String>) connection -> connection.getMetaData().getDatabaseProductName());
    }
}
