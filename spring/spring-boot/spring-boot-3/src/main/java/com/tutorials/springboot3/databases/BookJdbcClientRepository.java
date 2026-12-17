package com.tutorials.springboot3.databases;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * {@code books} through {@link JdbcClient}: the fluent API Spring Framework 6.1 put in front of
 * {@code JdbcTemplate} and {@code NamedParameterJdbcTemplate}. Boot 3.2+ auto-configures one
 * ({@code JdbcClientAutoConfiguration}) on the same {@code DataSource} as JPA, so both share the
 * Hikari pool and, inside {@code @Transactional}, the same connection and transaction.
 *
 * <p>Compared with {@link BookJdbcTemplateRepository}: named parameters ({@code :isbn}) instead of
 * positional {@code ?}, no {@code RowMapper} (records and beans are mapped by column name), and
 * {@code optional()}, {@code single()} and {@code list()} instead of choosing between
 * {@code query} and {@code queryForObject}. Error translation is the same: a duplicate key is a
 * {@code DuplicateKeyException} on every database.
 *
 * @author Animesh Kumar Dubey
 */
@Repository
public class BookJdbcClientRepository implements BookSqlRepository {

    /** Explicit column list in every SELECT; the record mapping relies on these names. */
    private static final String SELECT = "select id, isbn, title, author, published_year, copies from books ";

    private final JdbcClient jdbc;

    /**
     * @param jdbc auto-configured by Boot from the application's DataSource
     */
    public BookJdbcClientRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public long insert(String isbn, String title, String author, int publishedYear, int copies) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.sql("insert into books (isbn, title, author, published_year, copies) "
                        + "values (:isbn, :title, :author, :year, :copies)")
                .param("isbn", isbn)
                .param("title", title)
                .param("author", author)
                .param("year", publishedYear)
                .param("copies", copies)
                // Name the key column: PostgreSQL would otherwise return the whole row and Oracle
                // its ROWID. Lower case, because the PostgreSQL driver quotes the name.
                .update(keys, "id");
        // A Number: Oracle and SQL Server return BigDecimal, MySQL BigInteger, PostgreSQL Long.
        return keys.getKey().longValue();
    }

    @Override
    public Optional<BookRow> findByIsbn(String isbn) {
        return jdbc.sql(SELECT + "where isbn = :isbn").param("isbn", isbn).query(BookRow.class).optional();
    }

    @Override
    public List<BookRow> findByAuthor(String author) {
        // lower() on both sides gives the same answer under case-sensitive and case-insensitive collations.
        return jdbc.sql(SELECT + "where lower(author) = lower(:author) order by title")
                .param("author", author).query(BookRow.class).list();
    }

    @Override
    public List<BookRow> findAll() {
        return jdbc.sql(SELECT + "order by title").query(BookRow.class).list();
    }

    @Override
    public boolean updateCopies(String isbn, int copies) {
        return jdbc.sql("update books set copies = :copies where isbn = :isbn")
                .param("copies", copies).param("isbn", isbn).update() == 1;
    }

    @Override
    public long count() {
        // query(Long.class) converts whatever numeric type count(*) has on this database.
        return jdbc.sql("select count(*) from books").query(Long.class).single();
    }

    @Override
    public boolean deleteByIsbn(String isbn) {
        return jdbc.sql("delete from books where isbn = :isbn").param("isbn", isbn).update() == 1;
    }

    @Override
    public void deleteAll() {
        jdbc.sql("delete from books").update();
    }
}
