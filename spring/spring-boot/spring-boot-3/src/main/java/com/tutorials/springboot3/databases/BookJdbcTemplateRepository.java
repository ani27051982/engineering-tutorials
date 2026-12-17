package com.tutorials.springboot3.databases;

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
 * The same operations as {@link BookJdbcClientRepository}, written with the classic
 * {@link JdbcTemplate} (Spring 1.0, still auto-configured by Boot and still the engine under
 * {@code JdbcClient}). Read the two classes side by side: same SQL, same results, more ceremony
 * here (positional {@code ?} parameters, a hand-written {@link RowMapper}, a
 * {@code PreparedStatementCreator} to get the generated key).
 *
 * <p>JdbcTemplate is still the API to reach for when you need its extras: {@code batchUpdate},
 * {@link ConnectionCallback} for raw JDBC (see {@link #databaseProductName()}), or stored
 * procedures through {@code SimpleJdbcCall}.
 *
 * @author Animesh Kumar Dubey
 */
@Repository
public class BookJdbcTemplateRepository implements BookSqlRepository {

    private static final String SELECT = "select id, isbn, title, author, published_year, copies from books ";

    /** Columns read by label; drivers match labels case-insensitively (Oracle returns ID, ISBN...). */
    private static final RowMapper<BookRow> ROW_MAPPER = (rs, rowNum) -> new BookRow(
            rs.getLong("id"), rs.getString("isbn"), rs.getString("title"), rs.getString("author"),
            rs.getInt("published_year"), rs.getInt("copies"));

    private final JdbcTemplate jdbc;

    /**
     * @param jdbc auto-configured by Boot from the application's DataSource
     */
    public BookJdbcTemplateRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public long insert(String isbn, String title, String author, int publishedYear, int copies) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            // new String[] {"id"}: ask for the key column by name (see BookJdbcClientRepository).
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
        return keys.getKey().longValue();
    }

    @Override
    public Optional<BookRow> findByIsbn(String isbn) {
        // query() + singleResult(): queryForObject() would throw EmptyResultDataAccessException on no rows.
        return Optional.ofNullable(DataAccessUtils.singleResult(jdbc.query(SELECT + "where isbn = ?", ROW_MAPPER, isbn)));
    }

    @Override
    public List<BookRow> findByAuthor(String author) {
        return jdbc.query(SELECT + "where lower(author) = lower(?) order by title", ROW_MAPPER, author);
    }

    @Override
    public List<BookRow> findAll() {
        return jdbc.query(SELECT + "order by title", ROW_MAPPER);
    }

    @Override
    public boolean updateCopies(String isbn, int copies) {
        return jdbc.update("update books set copies = ? where isbn = ?", copies, isbn) == 1;
    }

    @Override
    public long count() {
        // Number.class: count(*) is BIGINT on some databases, NUMBER or INT on others.
        return jdbc.queryForObject("select count(*) from books", Number.class).longValue();
    }

    @Override
    public boolean deleteByIsbn(String isbn) {
        return jdbc.update("delete from books where isbn = ?", isbn) == 1;
    }

    @Override
    public void deleteAll() {
        jdbc.update("delete from books");
    }

    /**
     * Raw JDBC through {@link ConnectionCallback}, for what neither API has a method for.
     *
     * @return the product name, e.g. "H2", "PostgreSQL", "MySQL", "Oracle", "Microsoft SQL Server"
     */
    public String databaseProductName() {
        return jdbc.execute((ConnectionCallback<String>) connection -> connection.getMetaData().getDatabaseProductName());
    }
}
