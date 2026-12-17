package com.tutorials.springboot4.catalog;

/**
 * The shelf a book belongs on. Written to JSON in lower case by the {@code @JacksonComponent}
 * in {@code com.tutorials.springboot4.jackson3}.
 *
 * @author Animesh Kumar Dubey
 */
public enum Genre {
    /** Novels and short stories. */
    FICTION,
    /** Programming and software engineering. */
    SOFTWARE,
    /** History and biography. */
    HISTORY
}
