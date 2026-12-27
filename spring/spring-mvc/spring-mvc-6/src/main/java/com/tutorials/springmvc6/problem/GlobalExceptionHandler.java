package com.tutorials.springmvc6.problem;

import com.tutorials.springmvc6.catalog.BookNotFoundException;
import com.tutorials.springmvc6.catalog.DuplicateIsbnException;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Turns every error into an RFC 9457 "problem detail" ({@code application/problem+json}),
 * the standard error format Spring 6.0 adopted.
 *
 * <p>Three building blocks, all new in 6.0:
 * <ul>
 *   <li>{@link ProblemDetail}: the body ({@code type}, {@code title}, {@code status},
 *       {@code detail}, {@code instance} + custom properties).</li>
 *   <li>{@code ErrorResponse}: implemented by all Spring MVC exceptions (and by
 *       {@code ErrorResponseException} subclasses such as {@code multipart.CoverNotFoundException}),
 *       so each one knows its own status and problem body.</li>
 *   <li>{@link ResponseEntityExceptionHandler}: a base class for {@code @ControllerAdvice} that
 *       already handles every Spring MVC exception and renders its {@code ProblemDetail}.
 *       We extend it and only customise what we need.</li>
 * </ul>
 * Compare with the hand-made {@code ApiError} of spring-mvc-5: the format is now standard and
 * the framework exceptions come pre-mapped.
 *
 * @author Animesh Kumar Dubey
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    /**
     * Domain exception to 404. Returning a {@link ProblemDetail} from an
     * {@code @ExceptionHandler} is enough: its status becomes the response status and the content
     * type becomes {@code application/problem+json}.
     *
     * @param ex the missing-book exception
     * @return the problem body
     */
    @ExceptionHandler(BookNotFoundException.class)
    public ProblemDetail bookNotFound(BookNotFoundException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, ex.getMessage());
        problem.setType(ProblemTypes.BOOK_NOT_FOUND);
        problem.setTitle("Book not found");
        problem.setProperty("bookId", ex.id()); // extension member: any extra JSON field
        return problem;
    }

    /**
     * Duplicate ISBN to 409.
     *
     * @param ex the conflict
     * @return the problem body
     */
    @ExceptionHandler(DuplicateIsbnException.class)
    public ProblemDetail duplicateIsbn(DuplicateIsbnException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, ex.getMessage());
        problem.setType(ProblemTypes.DUPLICATE_ISBN);
        problem.setTitle("Duplicate ISBN");
        problem.setProperty("isbn", ex.isbn());
        return problem;
    }

    /**
     * The database refused the write: 409. {@code BookService} checks for a taken ISBN first, but
     * another server on the same database can insert it between that check and our INSERT; then
     * only the UNIQUE constraint notices. Every other rule of the table was validated before, so
     * the ISBN is what clashed. The exception's own message (SQL, constraint names) stays hidden.
     *
     * @param ex Spring's translation of the vendor error
     * @return the same kind of problem as {@link #duplicateIsbn}
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ProblemDetail takenMeanwhile(DataIntegrityViolationException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "A book with this ISBN already exists");
        problem.setType(ProblemTypes.DUPLICATE_ISBN);
        problem.setTitle("Duplicate ISBN");
        return problem;
    }

    /**
     * {@code @Valid @RequestBody} failed: keep Spring's problem body and add the field errors.
     * Called by the base class; {@code ex.getBody()} is the ProblemDetail Spring prepared.
     */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        ProblemDetail problem = ex.getBody();
        problem.setType(ProblemTypes.VALIDATION);
        problem.setProperty("errors", fieldErrors(ex.getBindingResult().getFieldErrors()));
        return handleExceptionInternal(ex, problem, headers, status, request);
    }

    /**
     * Spring 6.1 method validation failed (a constrained {@code @PathVariable}/{@code @RequestParam},
     * or a {@code @Valid} body in a method that also has constrained parameters).
     */
    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(HandlerMethodValidationException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        Map<String, List<String>> messages = new TreeMap<>();
        for (ParameterValidationResult result : ex.getParameterValidationResults()) {
            if (result instanceof ParameterErrors errors) {
                // A validated object (e.g. the request body): report its fields.
                errors.getFieldErrors().forEach(fe ->
                        messages.computeIfAbsent(fe.getField(), k -> new ArrayList<>()).add(messageOf(fe)));
            } else {
                // A simple value (path variable, request parameter): report the parameter name.
                String name = result.getMethodParameter().getParameterName();
                result.getResolvableErrors().stream().map(MessageSourceResolvable::getDefaultMessage)
                        .forEach(m -> messages.computeIfAbsent(name, k -> new ArrayList<>()).add(m));
            }
        }
        ProblemDetail problem = ex.getBody();
        problem.setType(ProblemTypes.VALIDATION);
        problem.setProperty("errors", joinSorted(messages));
        return handleExceptionInternal(ex, problem, headers, status, request);
    }

    /** Field name to its messages, sorted (violations come in no particular order). */
    private static Map<String, String> fieldErrors(List<FieldError> errors) {
        Map<String, List<String>> messages = errors.stream().collect(Collectors.groupingBy(
                FieldError::getField, TreeMap::new,
                Collectors.mapping(GlobalExceptionHandler::messageOf, Collectors.toList())));
        return joinSorted(messages);
    }

    /**
     * A broken constraint has a message written for people. A value that could not be converted
     * ({@code sort=title}, {@code years.from=x}) has Spring's internal one, which names our Java
     * classes; clients get a neutral text instead.
     */
    private static String messageOf(FieldError error) {
        return error.isBindingFailure() ? "has an invalid value" : String.valueOf(error.getDefaultMessage());
    }

    /** Sorts each field's messages and joins them with "; " so the output is deterministic. */
    private static Map<String, String> joinSorted(Map<String, List<String>> messages) {
        Map<String, String> joined = new TreeMap<>();
        messages.forEach((field, list) -> joined.put(field, list.stream().sorted().collect(Collectors.joining("; "))));
        return joined;
    }
}
