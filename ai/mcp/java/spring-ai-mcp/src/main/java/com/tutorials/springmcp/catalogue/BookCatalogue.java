package com.tutorials.springmcp.catalogue;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The library catalogue: a tiny, thread-safe, in-memory domain service. It knows nothing about MCP;
 * the lessons put an MCP server in front of it.
 *
 * <p>Keeping the domain free of protocol types is the first design decision of any MCP server: the
 * same service can then sit behind MCP, REST and a CLI, and it can be unit tested without a
 * transport.
 *
 * <p>A copy of {@code mcp-sdk}'s catalogue, so this Maven project stands alone.
 *
 * @author Animesh Kumar Dubey
 */
public final class BookCatalogue {

    /** Thrown by {@link #reserve(String, String)} when the request cannot be honoured. */
    public static final class ReservationException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        /**
         * Creates the exception.
         *
         * @param message a message that is safe to show to a model and a user
         */
        public ReservationException(String message) {
            super(message);
        }
    }

    /**
     * Outcome of a successful reservation.
     *
     * @param reservationId deterministic id, {@code R-<member>-<book>}
     * @param book          the book, now unavailable
     * @param memberId      who reserved it
     */
    public record Reservation(String reservationId, Book book, String memberId) {
    }

    private final Map<String, Book> books = new LinkedHashMap<>();

    /** Creates a catalogue seeded with {@link #seedBooks()}. */
    public BookCatalogue() {
        this(seedBooks());
    }

    /**
     * Creates a catalogue with the given books.
     *
     * @param initial books, kept in this order
     */
    public BookCatalogue(List<Book> initial) {
        initial.forEach(b -> books.put(b.id(), b));
    }

    /**
     * The six books every lesson uses. Two are already out on loan, so "not available" paths are
     * covered without any setup.
     *
     * @return an immutable list
     */
    public static List<Book> seedBooks() {
        return List.of(
                new Book("B001", "Dune", "Frank Herbert", 1965, true),
                new Book("B002", "Foundation", "Isaac Asimov", 1951, false),
                new Book("B003", "The Hobbit", "J. R. R. Tolkien", 1937, true),
                new Book("B004", "Neuromancer", "William Gibson", 1984, true),
                new Book("B005", "The Left Hand of Darkness", "Ursula K. Le Guin", 1969, false),
                new Book("B006", "Hyperion", "Dan Simmons", 1989, true));
    }

    /**
     * Case-insensitive search over title and author, ordered by id, capped at {@code limit}.
     *
     * @param query free text (blank matches nothing)
     * @param limit maximum number of results, at least 1
     * @return matching books
     */
    public synchronized List<Book> search(String query, int limit) {
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (needle.isEmpty()) {
            return List.of();
        }
        return books.values().stream()
                .filter(b -> b.title().toLowerCase(Locale.ROOT).contains(needle)
                        || b.author().toLowerCase(Locale.ROOT).contains(needle))
                .sorted(Comparator.comparing(Book::id))
                .limit(Math.max(1, limit))
                .toList();
    }

    /**
     * Looks a book up by id.
     *
     * @param id catalogue id
     * @return the book, if present
     */
    public synchronized Optional<Book> find(String id) {
        return Optional.ofNullable(books.get(id));
    }

    /**
     * All books in id order.
     *
     * @return an immutable snapshot
     */
    public synchronized List<Book> all() {
        return List.copyOf(books.values());
    }

    /**
     * Reserves a book for a member. Not idempotent: the second call for the same book fails, which
     * is exactly why the MCP tool is annotated {@code idempotentHint=false}.
     *
     * @param id       catalogue id
     * @param memberId member reserving the book
     * @return the reservation
     * @throws ReservationException if the book is unknown or already out
     */
    public synchronized Reservation reserve(String id, String memberId) {
        Book book = books.get(id);
        if (book == null) {
            throw new ReservationException("No book with id " + id);
        }
        if (!book.available()) {
            throw new ReservationException(book.title() + " is not available right now");
        }
        Book reserved = book.withAvailable(false);
        books.put(id, reserved);
        return new Reservation("R-" + memberId + "-" + id, reserved, memberId);
    }
}
