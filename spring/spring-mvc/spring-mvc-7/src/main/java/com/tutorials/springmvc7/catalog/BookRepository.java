package com.tutorials.springmvc7.catalog;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe in-memory store for {@link Book}s: the default {@link BookStore}, used unless the
 * {@code jdbc} or {@code jpa} profile is active.
 *
 * <p>A real application would use a database (the {@code database} package shows two ways); an
 * in-memory map keeps the default setup free of external services while still being safe for concurrent requests (Tomcat serves each request
 * on its own thread, so a plain {@code HashMap} would not do).
 *
 * @author Animesh Kumar Dubey
 */
public class BookRepository implements BookStore {

    /** Books by id. ConcurrentHashMap: safe for concurrent reads and writes without locking. */
    private final Map<Long, Book> books = new ConcurrentHashMap<>();

    /** Id generator: incrementAndGet is atomic, so two concurrent saves never share an id. */
    private final AtomicLong ids = new AtomicLong();

    /**
     * Stores a new book and assigns it the next id.
     *
     * @param book the book to store; its own id is ignored
     * @return the stored copy, carrying its new id
     */
    @Override
    public Book save(Book book) {
        Book stored = book.withId(ids.incrementAndGet());
        books.put(stored.id(), stored);
        return stored;
    }

    /**
     * @param id catalogue id
     * @return the book, or {@link Optional#empty()} (never {@code null}: Optional is the
     *         idiomatic "maybe" for return values, @Nullable is for fields and parameters)
     */
    @Override
    public Optional<Book> findById(long id) {
        return Optional.ofNullable(books.get(id));
    }

    /**
     * @param isbn a 13-digit ISBN
     * @return the book with that ISBN, if any
     */
    @Override
    public Optional<Book> findByIsbn(String isbn) {
        return books.values().stream().filter(b -> b.isbn().equals(isbn)).findFirst();
    }

    /** @return every book, ordered by id so responses are stable (and golden files too) */
    @Override
    public List<Book> findAll() {
        return books.values().stream().sorted(Comparator.comparingLong(Book::id)).toList();
    }

    /** @return number of stored books */
    @Override
    public int count() {
        return books.size();
    }
}
