package com.tutorials.springmvc5.catalog;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Business rules of the catalogue: lookups, the "unique ISBN" rule and paging by limit.
 *
 * <p>One instance serves every request thread. The methods that look first and write second
 * ({@code create}, {@code update}) are {@code synchronized}, and so is {@code delete}: otherwise two
 * requests can both see "ISBN is free" and both save, or an update can bring back a book that was
 * deleted in between. The lock covers this JVM only; with several servers on one database the
 * UNIQUE constraint is what decides (see {@code errors.GlobalExceptionHandler}).
 *
 * <p>Deliberately free of Spring annotations: it is registered as a bean in
 * {@link CatalogConfig}, which keeps the class easy to unit-test with a plain {@code new} and a
 * mocked repository (constructor injection, no field injection).
 *
 * @author Animesh Kumar Dubey
 */
public class BookService {

    /** Largest page the API hands out; bigger "limit" values are rejected by the web layer. */
    public static final int MAX_LIMIT = 100;

    private final BookRepository repository;

    /**
     * @param repository where books are stored
     */
    public BookService(BookRepository repository) {
        this.repository = repository;
    }

    /**
     * Lists books, optionally only those of one author.
     *
     * @param author optional author filter, matched case-insensitively
     * @param limit  maximum number of books to return (the controller validates the range)
     * @return matching books ordered by id
     */
    public List<Book> list(Optional<String> author, int limit) {
        // Optional.map + orElse avoids an if/else: no filter means "accept every author".
        String wanted = author.map(a -> a.toLowerCase(Locale.ROOT)).orElse(null);
        return repository.findAll().stream()
                .filter(b -> wanted == null || b.getAuthor().toLowerCase(Locale.ROOT).contains(wanted))
                .limit(limit)
                .collect(Collectors.toList());
    }

    /**
     * @param id the book id
     * @return the book
     * @throws BookNotFoundException when no book has that id
     */
    public Book get(long id) {
        // orElseThrow with a Supplier: the exception is only built when it is needed.
        return repository.findById(id).orElseThrow(() -> new BookNotFoundException(id));
    }

    /**
     * Adds a new book.
     *
     * @param book the book without id
     * @return the saved book with its new id
     * @throws DuplicateIsbnException when another book has the same ISBN
     */
    public synchronized Book create(Book book) {
        repository.findByIsbn(book.getIsbn()).ifPresent(existing -> {
            throw new DuplicateIsbnException(book.getIsbn());
        });
        return repository.save(book);
    }

    /**
     * Replaces every field of an existing book.
     *
     * @param id      the id of the book to change
     * @param changes the new values (its id is ignored)
     * @return the updated book
     * @throws BookNotFoundException  when no book has that id
     * @throws DuplicateIsbnException when the new ISBN belongs to a different book
     */
    public synchronized Book update(long id, Book changes) {
        get(id); // throws 404 first: updating a missing book is "not found", not "conflict"
        repository.findByIsbn(changes.getIsbn())
                .filter(other -> other.getId() != id)
                .ifPresent(other -> {
                    throw new DuplicateIsbnException(changes.getIsbn());
                });
        return repository.save(changes.withId(id));
    }

    /**
     * @param id the id of the book to delete
     * @throws BookNotFoundException when no book has that id
     */
    public synchronized void delete(long id) {
        if (!repository.deleteById(id)) {
            throw new BookNotFoundException(id);
        }
    }

    /**
     * @return number of distinct authors in the catalogue (used by the stats endpoint)
     */
    public long authorCount() {
        return repository.findAll().stream().map(Book::getAuthor).distinct().count();
    }

    /**
     * @return number of books in the catalogue
     */
    public int bookCount() {
        return repository.findAll().size();
    }
}
