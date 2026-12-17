package com.tutorials.springboot4.databases;

import com.tutorials.springboot4.catalog.Genre;

import org.jspecify.annotations.Nullable;

/**
 * One row of the {@code books} table as plain JDBC sees it: no persistence context, no lazy loading.
 *
 * <p>{@code JdbcClient.query(BookRow.class)} maps columns to components by name, turning
 * {@code published_year} into {@code publishedYear}, ignoring the case of the labels (Oracle
 * reports them in upper case) and converting the {@code genre} text to the enum.
 *
 * @param id            database id
 * @param isbn          13-digit ISBN
 * @param title         title
 * @param subtitle      optional subtitle (a nullable column)
 * @param author        author(s)
 * @param publishedYear year of publication
 * @param genre         shelf, stored by name
 * @author Animesh Kumar Dubey
 */
public record BookRow(long id, String isbn, String title, @Nullable String subtitle, String author,
                      int publishedYear, Genre genre) {
}
