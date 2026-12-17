package com.tutorials.springboot2.catalog;

/**
 * JSON shape returned by the API for one book.
 *
 * <p>An immutable value class (Java 11 has no records). Jackson serialises it through the getters,
 * so the JSON keys are {@code id, isbn, title, author, publishedYear, copies}.
 *
 * @author Animesh Kumar Dubey
 */
public final class BookResponse {

    private final Long id;
    private final String isbn;
    private final String title;
    private final String author;
    private final int publishedYear;
    private final int copies;

    private BookResponse(Long id, String isbn, String title, String author, int publishedYear, int copies) {
        this.id = id;
        this.isbn = isbn;
        this.title = title;
        this.author = author;
        this.publishedYear = publishedYear;
        this.copies = copies;
    }

    /**
     * Maps an entity to its API representation. Keeping the mapping in one place means the
     * entity can never leak to the client by accident (and with it lazy-loading surprises).
     *
     * @param book a persisted book
     * @return the response DTO
     */
    public static BookResponse from(Book book) {
        return new BookResponse(book.getId(), book.getIsbn(), book.getTitle(), book.getAuthor(),
                book.getPublishedYear(), book.getCopies());
    }

    /** @return database id */
    public Long getId() {
        return id;
    }

    /** @return normalised ISBN */
    public String getIsbn() {
        return isbn;
    }

    /** @return title */
    public String getTitle() {
        return title;
    }

    /** @return author */
    public String getAuthor() {
        return author;
    }

    /** @return year of publication */
    public int getPublishedYear() {
        return publishedYear;
    }

    /** @return copies owned */
    public int getCopies() {
        return copies;
    }
}
