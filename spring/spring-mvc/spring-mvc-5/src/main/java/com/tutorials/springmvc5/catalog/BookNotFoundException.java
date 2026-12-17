package com.tutorials.springmvc5.catalog;

/**
 * Thrown by the service when a book id does not exist.
 *
 * <p>It is a plain domain exception with no Spring or HTTP types in it: the web layer decides
 * that it means "404 Not Found" (see {@code errors.GlobalExceptionHandler}), so the service can
 * be reused outside HTTP.
 *
 * @author Animesh Kumar Dubey
 */
public class BookNotFoundException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** The id that was looked up. */
    private final long id;

    /**
     * @param id the id that was not found
     */
    public BookNotFoundException(long id) {
        super("No book with id " + id);
        this.id = id;
    }

    /** @return the id that was not found */
    public long getId() {
        return id;
    }
}
