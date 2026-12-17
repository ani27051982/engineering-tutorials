package com.tutorials.springboot2.databases;

/**
 * One row of the {@code books} table as plain JDBC sees it: no JPA annotations, no persistence
 * context, no lazy loading. {@link BookJdbcRepository} builds it with a {@code RowMapper}.
 *
 * <p>Java 11 has no records, so this is a small immutable class. The JPA entity
 * {@code catalog.Book} maps the very same table; the two styles share one schema.
 *
 * @author Animesh Kumar Dubey
 */
public final class BookRow {

    private final long id;
    private final String isbn;
    private final String title;
    private final String author;
    private final int publishedYear;
    private final int copies;

    /**
     * @param id            database id
     * @param isbn          normalised ISBN
     * @param title         title
     * @param author        author
     * @param publishedYear year of publication
     * @param copies        copies owned
     */
    public BookRow(long id, String isbn, String title, String author, int publishedYear, int copies) {
        this.id = id;
        this.isbn = isbn;
        this.title = title;
        this.author = author;
        this.publishedYear = publishedYear;
        this.copies = copies;
    }

    /** @return the database id */
    public long getId() {
        return id;
    }

    /** @return the normalised ISBN */
    public String getIsbn() {
        return isbn;
    }

    /** @return the title */
    public String getTitle() {
        return title;
    }

    /** @return the author */
    public String getAuthor() {
        return author;
    }

    /** @return the year of publication */
    public int getPublishedYear() {
        return publishedYear;
    }

    /** @return the number of copies owned */
    public int getCopies() {
        return copies;
    }

    @Override
    public String toString() {
        return title + " by " + author + " (" + publishedYear + ", " + copies + " copies)";
    }
}
