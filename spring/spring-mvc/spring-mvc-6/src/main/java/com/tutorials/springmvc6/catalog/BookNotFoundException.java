package com.tutorials.springmvc6.catalog;

/**
 * The requested book id does not exist. A plain domain exception: the web layer
 * ({@code problem.GlobalExceptionHandler}) turns it into an RFC 9457 problem with status 404.
 *
 * @author Animesh Kumar Dubey
 */
public class BookNotFoundException extends RuntimeException {

    private final long id;

    /**
     * @param id the missing id
     */
    public BookNotFoundException(long id) {
        super("No book with id " + id);
        this.id = id;
    }

    /** @return the missing id */
    public long id() {
        return id;
    }
}
