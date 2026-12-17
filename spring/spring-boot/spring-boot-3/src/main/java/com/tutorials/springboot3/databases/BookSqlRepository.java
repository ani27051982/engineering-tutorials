package com.tutorials.springboot3.databases;

import java.util.List;
import java.util.Optional;

/**
 * The SQL operations on {@code books}, implemented twice so the two Spring JDBC APIs can be read
 * side by side: {@link BookJdbcClientRepository} (the fluent {@code JdbcClient}, Framework 6.1) and
 * {@link BookJdbcTemplateRepository} (the classic {@code JdbcTemplate}). The tests run every
 * operation against both, on H2 and on each real database.
 *
 * @author Animesh Kumar Dubey
 */
public interface BookSqlRepository {

    /**
     * Inserts a row and returns the id the identity column generated.
     *
     * @param isbn          normalised ISBN-13
     * @param title         title
     * @param author        author
     * @param publishedYear year of publication
     * @param copies        copies owned
     * @return the generated id
     */
    long insert(String isbn, String title, String author, int publishedYear, int copies);

    /**
     * @param isbn normalised ISBN-13
     * @return the row, or empty when unknown
     */
    Optional<BookRow> findByIsbn(String isbn);

    /**
     * @param author author in any case
     * @return the author's rows sorted by title
     */
    List<BookRow> findByAuthor(String author);

    /** @return every row sorted by title */
    List<BookRow> findAll();

    /**
     * @param isbn   normalised ISBN-13
     * @param copies new number of copies
     * @return {@code true} when a row was updated
     */
    boolean updateCopies(String isbn, int copies);

    /** @return number of rows */
    long count();

    /**
     * @param isbn normalised ISBN-13
     * @return {@code true} when a row was deleted
     */
    boolean deleteByIsbn(String isbn);

    /** Empties the table (the tests start from a known state). */
    void deleteAll();
}
