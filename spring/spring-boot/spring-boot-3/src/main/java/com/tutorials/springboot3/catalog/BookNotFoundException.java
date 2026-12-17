package com.tutorials.springboot3.catalog;

import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * "No such book", rendered as an RFC 9457 problem document with status 404.
 *
 * <p>Extending {@link ErrorResponseException} (Framework 6) means the exception <em>carries its own
 * HTTP response</em>: status, {@link ProblemDetail} body and headers. Spring MVC renders it as
 * {@code application/problem+json} without any {@code @ExceptionHandler}, which replaces the
 * hand-written {@code ApiError} class of the Boot 2 module.
 *
 * @author Animesh Kumar Dubey
 */
public class BookNotFoundException extends ErrorResponseException {

    private static final long serialVersionUID = 1L;

    /** Stable identifier of this problem type; clients can switch on it. */
    public static final URI TYPE = URI.create("https://tutorials.example/problems/book-not-found");

    /**
     * @param id the id that was looked up
     */
    public BookNotFoundException(long id) {
        super(HttpStatus.NOT_FOUND, problem(id), null);
    }

    private static ProblemDetail problem(long id) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "Book " + id + " does not exist");
        problem.setType(TYPE);
        problem.setTitle("Book not found");
        // Extension members ("properties") are written as extra top-level JSON fields.
        problem.setProperty("bookId", id);
        return problem;
    }
}
