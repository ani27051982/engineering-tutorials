package com.tutorials.springboot4.databases;

import java.sql.Types;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import com.tutorials.springboot4.catalog.Genre;

import org.jspecify.annotations.Nullable;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * {@code books} through {@link JdbcClient}, the fluent front of {@code JdbcTemplate} and
 * {@code NamedParameterJdbcTemplate} (Framework 6.1). In Boot 4 its auto-configuration lives in the
 * {@code spring-boot-jdbc} module, which {@code spring-boot-starter-data-jpa} brings along, so the
 * client shares the Hikari pool and, inside {@code @Transactional}, the transaction with JPA.
 *
 * <p>Compared with {@link BookJdbcTemplateRepository}: named parameters instead of positional
 * {@code ?}, no {@code RowMapper} (the record is mapped by column name, the enum converted from
 * its text), and {@code optional()} / {@code single()} / {@code list()} instead of choosing
 * between {@code query} and {@code queryForObject}.
 *
 * @author Animesh Kumar Dubey
 */
@Repository
public class BookJdbcClientRepository implements BookSqlRepository {

    /** Explicit column list in every SELECT; the record mapping relies on these names. */
    private static final String SELECT =
            "select id, isbn, title, subtitle, author, published_year, genre from books ";

    private final JdbcClient jdbc;

    /**
     * @param jdbc auto-configured by Boot from the application's DataSource
     */
    public BookJdbcClientRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public long insert(String isbn, String title, @Nullable String subtitle, String author, int publishedYear, Genre genre) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.sql("insert into books (isbn, title, subtitle, author, published_year, genre) "
                        + "values (:isbn, :title, :subtitle, :author, :year, :genre)")
                .param("isbn", isbn)
                .param("title", title)
                // A null needs its SQL type on some drivers; the String type tells JDBC "VARCHAR".
                .param("subtitle", subtitle, Types.VARCHAR)
                .param("author", author)
                .param("year", publishedYear)
                .param("genre", genre.name()) // stored by name, like @Enumerated(EnumType.STRING)
                // Name the key column: PostgreSQL would otherwise return the whole row and Oracle
                // its ROWID. Lower case, because the PostgreSQL driver quotes the name.
                .update(keys, "id");
        // A Number: Oracle and SQL Server return BigDecimal, MySQL BigInteger, PostgreSQL Long.
        return Objects.requireNonNull(keys.getKey()).longValue();
    }

    @Override
    public Optional<BookRow> findByIsbn(String isbn) {
        return jdbc.sql(SELECT + "where isbn = :isbn").param("isbn", isbn).query(BookRow.class).optional();
    }

    @Override
    public List<BookRow> findByGenre(Genre genre) {
        return jdbc.sql(SELECT + "where genre = :genre order by id").param("genre", genre.name())
                .query(BookRow.class).list();
    }

    @Override
    public List<BookRow> findAll() {
        return jdbc.sql(SELECT + "order by id").query(BookRow.class).list();
    }

    @Override
    public boolean updateSubtitle(String isbn, @Nullable String subtitle) {
        return jdbc.sql("update books set subtitle = :subtitle where isbn = :isbn")
                .param("subtitle", subtitle, Types.VARCHAR).param("isbn", isbn).update() == 1;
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
