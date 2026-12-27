package com.tutorials.springmvc6.catalog;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/**
 * Business rules of the catalogue. No web types, no Spring annotations: registered as a bean in
 * {@link CatalogConfig} and unit-tested with plain {@code new}.
 *
 * <p>One instance serves every request thread. The methods that look first and write second
 * ({@code create}, {@code update}) are {@code synchronized}, and so is {@code delete}: otherwise two
 * requests can both see "ISBN is free" and both save, or an update can bring back a book that was
 * deleted in between. The lock covers this JVM only; with several servers on one database the
 * UNIQUE constraint is what decides (see {@code problem.GlobalExceptionHandler}).
 *
 * @author Animesh Kumar Dubey
 */
public class BookService {

    /** Largest page size the API hands out. */
    public static final int MAX_LIMIT = 100;

    /** How search results can be ordered. */
    public enum SortOrder { ID, TITLE, YEAR }

    private final BookStore repository;

    /**
     * @param repository where books are stored: in memory, JDBC or JPA
     */
    public BookService(BookStore repository) {
        this.repository = repository;
    }

    /**
     * @param author optional author fragment (case-insensitive), {@code null} for all
     * @param limit  maximum number of results
     * @return matching books ordered by id
     */
    public List<Book> list(String author, int limit) {
        return search(author, null, null, SortOrder.ID).stream().limit(limit).toList();
    }

    /**
     * Flexible search used by the record-binding example.
     *
     * @param author   optional author fragment
     * @param fromYear optional lower bound (inclusive)
     * @param toYear   optional upper bound (inclusive)
     * @param sort     result order
     * @return matching books
     */
    public List<Book> search(String author, Integer fromYear, Integer toYear, SortOrder sort) {
        // Build the filter from small predicates; absent criteria accept everything.
        Predicate<Book> filter = b -> true;
        if (author != null && !author.isBlank()) {
            String wanted = author.toLowerCase(Locale.ROOT);
            filter = filter.and(b -> b.author().toLowerCase(Locale.ROOT).contains(wanted));
        }
        if (fromYear != null) {
            filter = filter.and(b -> b.year() >= fromYear);
        }
        if (toYear != null) {
            filter = filter.and(b -> b.year() <= toYear);
        }
        // Java 14+ switch expression: exhaustive over the enum, no "break", no default needed.
        Comparator<Book> order = switch (sort) {
            case ID -> Comparator.comparing(Book::id);
            case TITLE -> Comparator.comparing(Book::title);
            case YEAR -> Comparator.comparingInt(Book::year).thenComparing(Book::id);
        };
        return repository.findAll().stream().filter(filter).sorted(order).toList();
    }

    /**
     * @param id the id
     * @return the book
     * @throws BookNotFoundException when unknown
     */
    public Book get(long id) {
        return repository.findById(id).orElseThrow(() -> new BookNotFoundException(id));
    }

    /**
     * @param book an unsaved book
     * @return the saved book
     * @throws DuplicateIsbnException when the ISBN is taken
     */
    public synchronized Book create(Book book) {
        repository.findByIsbn(book.isbn()).ifPresent(existing -> {
            throw new DuplicateIsbnException(book.isbn());
        });
        return repository.save(book);
    }

    /**
     * @param id      the book to replace
     * @param changes the new values
     * @return the updated book
     */
    public synchronized Book update(long id, Book changes) {
        get(id);
        repository.findByIsbn(changes.isbn())
                .filter(other -> other.id() != id)
                .ifPresent(other -> {
                    throw new DuplicateIsbnException(changes.isbn());
                });
        return repository.save(changes.withId(id));
    }

    /**
     * @param id the book to delete
     * @throws BookNotFoundException when unknown
     */
    public synchronized void delete(long id) {
        if (!repository.deleteById(id)) {
            throw new BookNotFoundException(id);
        }
    }
}
