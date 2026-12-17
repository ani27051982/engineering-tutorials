package com.tutorials.springmvc7.versioning;

import java.time.LocalDate;
import java.util.List;

import com.tutorials.springmvc7.catalog.Book;
import com.tutorials.springmvc7.catalog.Genre;
import com.tutorials.springmvc7.nullsafety.Titles;

import org.jspecify.annotations.Nullable;

/**
 * Version 2.0 representation: authors as a list, the subtitle, the genre and the date the book
 * was added. Changing {@code author} (a string) to {@code authors} (an array) is a breaking change
 * for 1.0 clients, which is exactly why the API needed a new version.
 *
 * @param id       catalogue id
 * @param isbn     13-digit ISBN
 * @param title    main title
 * @param subtitle optional subtitle (JSON {@code null} when absent)
 * @param authors  one entry per author
 * @param year     publication year
 * @param genre    shelf, written in lower case by the Jackson 3 module
 * @param addedOn  ISO date, Jackson 3's default date format
 * @author Animesh Kumar Dubey
 */
public record BookV2(long id, String isbn, String title, @Nullable String subtitle, List<String> authors,
                     int year, Genre genre, LocalDate addedOn) {

    /**
     * @param book the domain object
     * @return its 2.0 view
     */
    public static BookV2 from(Book book) {
        return new BookV2(book.id(), book.isbn(), book.title(), book.subtitle(),
                Titles.splitAuthors(book.author()), book.year(), book.genre(), book.addedOn());
    }
}
