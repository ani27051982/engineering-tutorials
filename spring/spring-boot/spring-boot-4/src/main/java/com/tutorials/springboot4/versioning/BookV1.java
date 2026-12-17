package com.tutorials.springboot4.versioning;

import com.tutorials.springboot4.catalog.Book;

/**
 * Version 1.0 representation: flat, one author string.
 *
 * @param id     catalogue id
 * @param title  title
 * @param author all authors in one string
 * @param year   publication year
 * @author Animesh Kumar Dubey
 */
public record BookV1(long id, String title, String author, int year) {

    /**
     * @param book the entity (already saved, so its id is set)
     * @return the 1.0 view
     */
    public static BookV1 from(Book book) {
        return new BookV1(idOf(book), book.getTitle(), book.getAuthor(), book.getPublishedYear());
    }

    /**
     * Unwraps the nullable entity id. Views are only built from saved entities, so a null id is
     * a programming error, reported loudly instead of being written as JSON null.
     *
     * @param book a saved entity
     * @return its id
     */
    static long idOf(Book book) {
        Long id = book.getId();
        if (id == null) {
            throw new IllegalStateException("book " + book.getIsbn() + " has not been saved yet");
        }
        return id;
    }
}
