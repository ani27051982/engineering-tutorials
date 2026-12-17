package com.tutorials.springmvc5.catalog;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * Thread-safe in-memory {@link BookRepository}, good enough for a tutorial and for tests.
 *
 * <p>A servlet container serves requests on many threads at once, so the map is a
 * {@link ConcurrentHashMap} and ids come from an {@link AtomicLong}: no explicit locking needed.
 * Each Spring application context gets its own instance, so every test that starts a context
 * starts from the same seed data.
 *
 * @author Animesh Kumar Dubey
 */
public class InMemoryBookRepository implements BookRepository {

    /** id -> book. ConcurrentHashMap allows concurrent reads and writes from request threads. */
    private final Map<Long, Book> books = new ConcurrentHashMap<>();

    /** Next id to hand out; incrementAndGet is atomic, so two requests never get the same id. */
    private final AtomicLong sequence = new AtomicLong();

    @Override
    public List<Book> findAll() {
        // Java 8 streams: copy the values, sort by id, collect into a new list.
        return books.values().stream()
                .sorted(Comparator.comparing(Book::getId))
                .collect(Collectors.toList());
    }

    @Override
    public Optional<Book> findById(long id) {
        // Optional.ofNullable turns "map.get returned null" into an explicit empty value.
        return Optional.ofNullable(books.get(id));
    }

    @Override
    public Optional<Book> findByIsbn(String isbn) {
        String wanted = Book.canonicalIsbn(isbn);
        return books.values().stream().filter(b -> b.getIsbn().equals(wanted)).findFirst();
    }

    @Override
    public Book save(Book book) {
        // A book without id is new: give it the next id. A book with id replaces the old value.
        Book stored = book.getId() == null ? book.withId(sequence.incrementAndGet()) : book;
        books.put(stored.getId(), stored);
        return stored;
    }

    @Override
    public boolean deleteById(long id) {
        return books.remove(id) != null;
    }

    /**
     * Convenience for seeding: saves each book in order.
     *
     * @param seed books without ids
     * @return the saved books, with ids 1..n on a fresh repository
     */
    public List<Book> saveAll(List<Book> seed) {
        List<Book> saved = new ArrayList<>();
        seed.forEach(b -> saved.add(save(b)));
        return saved;
    }
}
