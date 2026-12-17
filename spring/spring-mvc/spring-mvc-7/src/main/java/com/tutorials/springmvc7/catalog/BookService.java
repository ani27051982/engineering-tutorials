package com.tutorials.springmvc7.catalog;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.function.Predicate;

import org.jspecify.annotations.Nullable;

/**
 * Business logic of the catalogue: lookups, filtering and adding books with their rules.
 *
 * <p>Plain Java with constructor injection: the class does not know Spring at all, which keeps
 * it trivial to unit test. {@link CatalogConfig} creates it as a bean.
 *
 * @author Animesh Kumar Dubey
 */
public class BookService {

    private final BookStore repository;

    /** Source of "today" for {@code addedOn}; injected so tests can fix the date. */
    private final Clock clock;

    /**
     * @param repository where books are stored: in memory, JDBC or JPA
     * @param clock      the clock used to stamp new books
     */
    public BookService(BookStore repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    /**
     * @param id catalogue id
     * @return the book
     * @throws BookNotFoundException if no book has that id
     */
    public Book get(long id) {
        return repository.findById(id).orElseThrow(() -> new BookNotFoundException(id));
    }

    /** @return every book ordered by id */
    public List<Book> all() {
        return repository.findAll();
    }

    /**
     * Books matching a predicate, at most {@code limit} of them.
     *
     * @param filter which books to keep
     * @param limit  maximum number of results
     * @return the matching books, ordered by id
     */
    public List<Book> find(Predicate<Book> filter, int limit) {
        return repository.findAll().stream().filter(filter).limit(limit).toList();
    }

    /** @return how many books the catalogue holds */
    public int count() {
        return repository.count();
    }

    /**
     * Adds a book after checking the business rules.
     *
     * @param isbn     13 digits
     * @param title    non-blank title
     * @param subtitle optional subtitle; blank is treated as "none"
     * @param author   non-blank author
     * @param year     between 1450 (printing press) and next year
     * @param genre    the shelf
     * @return the stored book with its new id
     * @throws InvalidBookException if a rule is broken
     */
    public Book add(String isbn, String title, @Nullable String subtitle, String author, int year, Genre genre) {
        // Each rule gives the client a precise message instead of a generic "bad request".
        if (!isbn.matches("\\d{13}")) {
            throw new InvalidBookException("isbn must be exactly 13 digits");
        }
        if (title.isBlank()) {
            throw new InvalidBookException("title must not be blank");
        }
        if (author.isBlank()) {
            throw new InvalidBookException("author must not be blank");
        }
        int nextYear = LocalDate.now(clock).getYear() + 1;
        if (year < 1450 || year > nextYear) {
            throw new InvalidBookException("year must be between 1450 and " + nextYear);
        }
        if (repository.findByIsbn(isbn).isPresent()) {
            throw new InvalidBookException("a book with isbn " + isbn + " already exists");
        }
        // Normalise "" and "   " to null: the API then has one way to say "no subtitle".
        String cleanSubtitle = (subtitle == null || subtitle.isBlank()) ? null : subtitle.strip();
        return repository.save(new Book(0, isbn, title.strip(), cleanSubtitle, author.strip(), year, genre,
                LocalDate.now(clock)));
    }
}
