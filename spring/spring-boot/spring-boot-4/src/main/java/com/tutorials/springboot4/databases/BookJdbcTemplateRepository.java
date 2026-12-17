package com.tutorials.springboot4.databases;

import java.sql.PreparedStatement;
import java.sql.Types;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import com.tutorials.springboot4.catalog.Genre;

import org.jspecify.annotations.Nullable;

import org.springframework.dao.support.DataAccessUtils;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * The same operations as {@link BookJdbcClientRepository}, written with the classic
 * {@link JdbcTemplate}: same SQL, same results, more ceremony (positional {@code ?} parameters, a
 * hand-written {@link RowMapper}, a {@code PreparedStatementCreator} for the generated key).
 *
 * <p>JdbcTemplate is still the API for its extras: {@code batchUpdate}, {@link ConnectionCallback}
 * for raw JDBC (see {@link #databaseProductName()}), stored procedures through {@code SimpleJdbcCall}.
 *
 * @author Animesh Kumar Dubey
 */
@Repository
public class BookJdbcTemplateRepository implements BookSqlRepository {

    private static final String SELECT =
            "select id, isbn, title, subtitle, author, published_year, genre from books ";

    /** Columns read by label (drivers match labels case-insensitively); the genre text becomes the enum. */
    private static final RowMapper<BookRow> ROW_MAPPER = (rs, rowNum) -> new BookRow(
            rs.getLong("id"), rs.getString("isbn"), rs.getString("title"), rs.getString("subtitle"),
            rs.getString("author"), rs.getInt("published_year"), Genre.valueOf(rs.getString("genre")));

    private final JdbcTemplate jdbc;

    /**
     * @param jdbc auto-configured by Boot from the application's DataSource
     */
    public BookJdbcTemplateRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public long insert(String isbn, String title, @Nullable String subtitle, String author, int publishedYear, Genre genre) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    "insert into books (isbn, title, subtitle, author, published_year, genre) values (?, ?, ?, ?, ?, ?)",
                    new String[] {"id"}); // the key column by name (see BookJdbcClientRepository)
            statement.setString(1, isbn);
            statement.setString(2, title);
            if (subtitle == null) {
                statement.setNull(3, Types.VARCHAR); // setString(null) works on most drivers, setNull on all
            } else {
                statement.setString(3, subtitle);
            }
            statement.setString(4, author);
            statement.setInt(5, publishedYear);
            statement.setString(6, genre.name());
            return statement;
        }, keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }

    @Override
    public Optional<BookRow> findByIsbn(String isbn) {
        // query() + singleResult(): queryForObject() would throw EmptyResultDataAccessException on no rows.
        return Optional.ofNullable(DataAccessUtils.singleResult(jdbc.query(SELECT + "where isbn = ?", ROW_MAPPER, isbn)));
    }

    @Override
    public List<BookRow> findByGenre(Genre genre) {
        return jdbc.query(SELECT + "where genre = ? order by id", ROW_MAPPER, genre.name());
    }

    @Override
    public List<BookRow> findAll() {
        return jdbc.query(SELECT + "order by id", ROW_MAPPER);
    }

    @Override
    public boolean updateSubtitle(String isbn, @Nullable String subtitle) {
        return jdbc.update("update books set subtitle = ? where isbn = ?", subtitle, isbn) == 1;
    }

    @Override
    public long count() {
        // Number.class: count(*) is BIGINT on some databases, NUMBER or INT on others.
        Number count = jdbc.queryForObject("select count(*) from books", Number.class);
        return Objects.requireNonNull(count).longValue();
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
        String name = jdbc.execute((ConnectionCallback<String>) connection -> connection.getMetaData().getDatabaseProductName());
        return Objects.requireNonNull(name);
    }
}
