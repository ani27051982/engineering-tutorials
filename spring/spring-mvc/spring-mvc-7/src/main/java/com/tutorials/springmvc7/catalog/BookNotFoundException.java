package com.tutorials.springmvc7.catalog;

/**
 * Thrown when a book id does not exist. The {@code problem} package turns it into a 404
 * {@code application/problem+json} response.
 *
 * @author Animesh Kumar Dubey
 */
public class BookNotFoundException extends RuntimeException {

    private final long id;

    /**
     * @param id the id that was looked up
     */
    public BookNotFoundException(long id) {
        super("Book " + id + " does not exist");
        this.id = id;
    }

    /** @return the id that was looked up */
    public long getId() {
        return id;
    }
}
