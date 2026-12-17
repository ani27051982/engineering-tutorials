package com.tutorials.springboot2.catalog;

/**
 * Thrown when a book id does not exist; {@link ApiErrorHandler} turns it into HTTP 404.
 *
 * <p>A dedicated exception type (instead of returning {@code null}) keeps the service API honest and
 * lets one {@code @ExceptionHandler} produce the same error body everywhere.
 *
 * @author Animesh Kumar Dubey
 */
public class BookNotFoundException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * @param id the id that was looked up
     */
    public BookNotFoundException(long id) {
        super("Book " + id + " not found");
    }
}
