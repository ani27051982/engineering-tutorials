package com.tutorials.springboot4.versioning;

import java.util.Arrays;
import java.util.List;

import com.tutorials.springboot4.catalog.Book;
import com.tutorials.springboot4.catalog.Genre;

import org.jspecify.annotations.Nullable;

/**
 * Version 2.0 representation: authors as a list, subtitle and genre. Turning {@code author}
 * (string) into {@code authors} (array) breaks 1.0 clients, hence a new API version.
 *
 * @param id       catalogue id
 * @param isbn     ISBN
 * @param title    title
 * @param subtitle optional subtitle
 * @param authors  one entry per author
 * @param year     publication year
 * @param genre    shelf (lower case in JSON, see the jackson3 package)
 * @author Animesh Kumar Dubey
 */
public record BookV2(long id, String isbn, String title, @Nullable String subtitle, List<String> authors,
                     int year, Genre genre) {

    /**
     * @param book a saved entity
     * @return the 2.0 view
     */
    public static BookV2 from(Book book) {
        List<String> authors = Arrays.stream(book.getAuthor().split("\\s*&\\s*")).map(String::strip).toList();
        return new BookV2(BookV1.idOf(book), book.getIsbn(), book.getTitle(), book.getSubtitle(), authors,
                book.getPublishedYear(), book.getGenre());
    }
}
