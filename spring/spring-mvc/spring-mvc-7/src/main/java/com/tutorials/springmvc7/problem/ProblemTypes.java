package com.tutorials.springmvc7.problem;

import java.net.URI;

/**
 * The {@code type} URIs of this API's problems. RFC 9457 recommends a stable URI per kind of
 * problem so clients can branch on it (never on the human-readable title or detail).
 *
 * @author Animesh Kumar Dubey
 */
public final class ProblemTypes {

    /** Base of every type URI. */
    public static final String BASE = "https://catalog.example.com/problems/";

    /** Unknown book id. */
    public static final URI BOOK_NOT_FOUND = URI.create(BASE + "book-not-found");

    /** A new book broke a business rule. */
    public static final URI INVALID_BOOK = URI.create(BASE + "invalid-book");

    /** The warehouse kept failing after every retry. */
    public static final URI WAREHOUSE_UNAVAILABLE = URI.create(BASE + "warehouse-unavailable");

    /** A concurrency limit rejected the call. */
    public static final URI BUSY = URI.create(BASE + "busy");

    private ProblemTypes() {
    }
}
