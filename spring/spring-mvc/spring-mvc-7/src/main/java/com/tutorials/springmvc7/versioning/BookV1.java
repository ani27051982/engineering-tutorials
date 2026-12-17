package com.tutorials.springmvc7.versioning;

import com.tutorials.springmvc7.catalog.Book;

/**
 * Version 1.0 representation of a book: flat and minimal, as the first API shipped it.
 *
 * @param id     catalogue id
 * @param title  main title only
 * @param author all authors in one string
 * @param year   publication year
 * @author Animesh Kumar Dubey
 */
public record BookV1(long id, String title, String author, int year) {

    /**
     * @param book the domain object
     * @return its 1.0 view
     */
    public static BookV1 from(Book book) {
        return new BookV1(book.id(), book.title(), book.author(), book.year());
    }
}
