package com.tutorials.springmvc7.problem;

import com.tutorials.springmvc7.catalog.BookNotFoundException;
import com.tutorials.springmvc7.catalog.InvalidBookException;
import com.tutorials.springmvc7.resilience.WarehouseUnavailableException;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.resilience.InvocationRejectedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Maps the application's exceptions to RFC 9457 problem details.
 *
 * <p>Extending {@link ResponseEntityExceptionHandler} also renders Spring MVC's own exceptions as
 * problems: 405 Method Not Allowed, 415, unreadable JSON and, new in Spring 7, the API versioning
 * errors (an unsupported or malformed {@code API-Version} gives a 400 problem).
 *
 * <p>Exceptions NOT handled here (e.g. a bug throwing {@code IllegalStateException}) are rendered
 * as a generic 500 problem because {@code WebConfig} enables
 * {@code renderUnhandledExceptions} (Spring 7.1); their message is not exposed.
 *
 * @author Animesh Kumar Dubey
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    /**
     * @param ex the exception
     * @return 404 problem with the id as an extra "bookId" member
     */
    @ExceptionHandler
    public ProblemDetail bookNotFound(BookNotFoundException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        problem.setType(ProblemTypes.BOOK_NOT_FOUND);
        problem.setTitle("Book not found");
        // Extension members: RFC 9457 allows any extra field; Spring writes them at the top level.
        problem.setProperty("bookId", ex.getId());
        return problem;
    }

    /**
     * @param ex the exception
     * @return 400 problem with the broken rule as detail
     */
    @ExceptionHandler
    public ProblemDetail invalidBook(InvalidBookException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
        problem.setType(ProblemTypes.INVALID_BOOK);
        problem.setTitle("Invalid book");
        return problem;
    }

    /**
     * The database refused the write. {@code BookService} checks for a taken ISBN first, but another
     * server on the same database can insert it between that check and our INSERT; then only the
     * UNIQUE constraint notices. Every other rule of the table was checked before, so the ISBN is
     * what clashed. The exception's own message (SQL, constraint names) stays hidden.
     *
     * @param ex Spring's translation of the vendor error
     * @return the same kind of problem as {@link #invalidBook}
     */
    @ExceptionHandler
    public ProblemDetail takenMeanwhile(DataIntegrityViolationException ex) {
        return invalidBook(new InvalidBookException("a book with this isbn already exists"));
    }

    /**
     * Thrown by the {@code @Retryable} method after its LAST attempt failed.
     *
     * @param ex the final failure
     * @return 502 Bad Gateway: our server is fine, the system behind it is not
     */
    @ExceptionHandler
    public ProblemDetail warehouseDown(WarehouseUnavailableException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, ex.getMessage());
        problem.setType(ProblemTypes.WAREHOUSE_UNAVAILABLE);
        problem.setTitle("Warehouse unavailable");
        return problem;
    }

    /**
     * Thrown by {@code @ConcurrencyLimit(policy = REJECT)} when the limit is reached.
     *
     * @param ex the rejection
     * @return 503 with {@code Retry-After: 1}, telling well-behaved clients when to come back
     */
    @ExceptionHandler
    public ResponseEntity<ProblemDetail> busy(InvocationRejectedException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                "Another run is in progress, try again shortly");
        problem.setType(ProblemTypes.BUSY);
        problem.setTitle("Busy");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, "1")
                .body(problem);
    }
}
