package com.tutorials.springboot3.databases;

/**
 * One row of the {@code books} table as plain JDBC sees it: no persistence context, no lazy loading.
 *
 * <p>A record works here (unlike for a JPA entity) because nothing has to mutate it after the
 * query. {@code JdbcClient.query(BookRow.class)} maps columns to components by name, turning
 * {@code published_year} into {@code publishedYear} and ignoring the case of the column labels
 * (Oracle reports them in upper case).
 *
 * @param id            database id
 * @param isbn          normalised ISBN-13
 * @param title         title
 * @param author        author
 * @param publishedYear year of publication
 * @param copies        copies owned
 * @author Animesh Kumar Dubey
 */
public record BookRow(long id, String isbn, String title, String author, int publishedYear, int copies) {
}
