package com.tutorials.springmvc6.multipart;

import com.tutorials.springmvc6.problem.ProblemTypes;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * A self-describing error: extends {@link ErrorResponseException} (Spring 6.0), so it carries its
 * own status and RFC 9457 body. No {@code @ExceptionHandler} is needed: Spring MVC (and
 * {@code ResponseEntityExceptionHandler}) render any {@code ErrorResponse} as it describes itself.
 *
 * @author Animesh Kumar Dubey
 */
public class CoverNotFoundException extends ErrorResponseException {

    /**
     * @param bookId the book without a cover
     */
    public CoverNotFoundException(long bookId) {
        super(HttpStatus.NOT_FOUND, problem(bookId), null);
    }

    private static ProblemDetail problem(long bookId) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND,
                "Book " + bookId + " has no cover image");
        problem.setType(ProblemTypes.COVER_NOT_FOUND);
        problem.setTitle("Cover not found");
        problem.setProperty("bookId", bookId);
        return problem;
    }
}
