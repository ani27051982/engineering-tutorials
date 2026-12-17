package com.tutorials.springmvc6.problem;

import java.net.URI;

/**
 * The {@code type} URIs of this API's problems.
 *
 * <p>RFC 9457 (which replaced RFC 7807) says {@code type} identifies the <em>kind</em> of
 * problem; clients branch on it instead of parsing {@code detail} text. It should be a stable
 * URI, ideally pointing at human-readable documentation. {@code about:blank} (the default) means
 * "nothing more specific than the HTTP status".
 *
 * @author Animesh Kumar Dubey
 */
public final class ProblemTypes {

    /** Base of all problem type URIs of this tutorial (example.org is reserved for examples). */
    private static final String BASE = "https://catalog.example.org/problems/";

    /** A book id that does not exist. */
    public static final URI BOOK_NOT_FOUND = URI.create(BASE + "book-not-found");

    /** An ISBN that another book already uses. */
    public static final URI DUPLICATE_ISBN = URI.create(BASE + "duplicate-isbn");

    /** Request data that breaks validation rules. */
    public static final URI VALIDATION = URI.create(BASE + "validation");

    /** A book without a cover image. */
    public static final URI COVER_NOT_FOUND = URI.create(BASE + "cover-not-found");

    /** An uploaded cover that is not PNG or JPEG. */
    public static final URI UNSUPPORTED_COVER = URI.create(BASE + "unsupported-cover");

    private ProblemTypes() {
    }
}
