package com.tutorials.springmvc6.catalog;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe in-memory book storage (one instance per application context): the default
 * {@link BookStore}, used unless the {@code jdbc} or {@code jpa} profile is active.
 *
 * <p>Same design as in spring-mvc-5, written with Java 17 conveniences such as
 * {@code Stream.toList()} (Java 16) instead of {@code collect(Collectors.toList())}.
 *
 * @author Animesh Kumar Dubey
 */
public class BookRepository implements BookStore {

    private final Map<Long, Book> books = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong();

    /** @return every book ordered by id */
    @Override
    public List<Book> findAll() {
        return books.values().stream().sorted(Comparator.comparing(Book::id)).toList();
    }

    /**
     * @param id the book id
     * @return the book, or empty
     */
    @Override
    public Optional<Book> findById(long id) {
        return Optional.ofNullable(books.get(id));
    }

    /**
     * @param isbn ISBN in any format
     * @return the book with that ISBN, or empty
     */
    @Override
    public Optional<Book> findByIsbn(String isbn) {
        String wanted = Book.canonicalIsbn(isbn);
        return books.values().stream().filter(b -> b.isbn().equals(wanted)).findFirst();
    }

    /**
     * Inserts (no id) or replaces (with id).
     *
     * @param book the book
     * @return the stored book with its id
     */
    @Override
    public Book save(Book book) {
        Book stored = book.id() == null ? book.withId(sequence.incrementAndGet()) : book;
        books.put(stored.id(), stored);
        return stored;
    }

    /**
     * @param id the id to remove
     * @return whether something was removed
     */
    @Override
    public boolean deleteById(long id) {
        return books.remove(id) != null;
    }
}
