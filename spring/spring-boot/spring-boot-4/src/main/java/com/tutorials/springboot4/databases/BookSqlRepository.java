package com.tutorials.springboot4.databases;

import java.util.List;
import java.util.Optional;

import com.tutorials.springboot4.catalog.Genre;

import org.jspecify.annotations.Nullable;

/**
 * The SQL operations on {@code books}, implemented twice so the two Spring JDBC APIs can be read
 * side by side: {@link BookJdbcClientRepository} (the fluent {@code JdbcClient}) and
 * {@link BookJdbcTemplateRepository} (the classic {@code JdbcTemplate}). The tests run every
 * operation against both, on H2 and on each real database.
 *
 * @author Animesh Kumar Dubey
 */
public interface BookSqlRepository {

    /**
     * Inserts a row and returns the id the identity column generated.
     *
     * @param isbn          13-digit ISBN
     * @param title         title
     * @param subtitle      optional subtitle
     * @param author        author(s)
     * @param publishedYear year of publication
     * @param genre         shelf
     * @return the generated id
     */
    long insert(String isbn, String title, @Nullable String subtitle, String author, int publishedYear, Genre genre);

    /**
     * @param isbn 13-digit ISBN
     * @return the row, or empty when unknown
     */
    Optional<BookRow> findByIsbn(String isbn);

    /**
     * @param genre a shelf
     * @return its rows ordered by id
     */
    List<BookRow> findByGenre(Genre genre);

    /** @return every row ordered by id */
    List<BookRow> findAll();

    /**
     * @param isbn     13-digit ISBN
     * @param subtitle new subtitle, or {@code null} to clear it
     * @return {@code true} when a row was updated
     */
    boolean updateSubtitle(String isbn, @Nullable String subtitle);

    /** @return number of rows */
    long count();

    /**
     * @param isbn 13-digit ISBN
     * @return {@code true} when a row was deleted
     */
    boolean deleteByIsbn(String isbn);

    /** Empties the table (the tests start from a known state). */
    void deleteAll();
}
