package com.tutorials.springmvc5.errors;

import com.tutorials.springmvc5.catalog.BookNotFoundException;
import com.tutorials.springmvc5.catalog.DuplicateIsbnException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

import javax.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Central place that turns exceptions from any {@code @RestController} into {@link ApiError}s.
 *
 * <p>{@code @RestControllerAdvice} (Spring 4.3) = {@code @ControllerAdvice} +
 * {@code @ResponseBody}: the {@code @ExceptionHandler} methods below apply to every annotated
 * controller, and their return values are written as JSON. Controllers stay free of try/catch.
 *
 * <p>Note: the advice does NOT apply to functional endpoints (RouterFunction); those handle
 * errors with {@code RouterFunction.onError}, see {@code functional.BookRouterConfig}.
 *
 * @author Animesh Kumar Dubey
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    /**
     * Unknown id -> 404.
     *
     * @param ex      the domain exception
     * @param request the current request (any servlet type can be a handler argument)
     * @return 404 with an error body
     */
    @ExceptionHandler(BookNotFoundException.class)
    public ResponseEntity<ApiError> notFound(BookNotFoundException ex, HttpServletRequest request) {
        return respond(ApiError.of(HttpStatus.NOT_FOUND, ex.getMessage(), request.getRequestURI()));
    }

    /**
     * ISBN already taken -> 409.
     *
     * @param ex      the domain exception
     * @param request the current request
     * @return 409 with an error body
     */
    @ExceptionHandler(DuplicateIsbnException.class)
    public ResponseEntity<ApiError> conflict(DuplicateIsbnException ex, HttpServletRequest request) {
        return respond(ApiError.of(HttpStatus.CONFLICT, ex.getMessage(), request.getRequestURI()));
    }

    /**
     * The database refused the write -> 409. {@code BookService} checks for a taken ISBN first, but
     * another server on the same database can insert it between that check and our INSERT; then
     * only the UNIQUE constraint notices. Every other rule of the table was validated before, so
     * the ISBN is what clashed. The exception's own message (SQL, constraint names) stays hidden.
     *
     * @param ex      Spring's translation of the vendor error
     * @param request the current request
     * @return 409 with an error body
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiError> takenMeanwhile(DataIntegrityViolationException ex, HttpServletRequest request) {
        return respond(ApiError.of(HttpStatus.CONFLICT, "A book with this ISBN already exists", request.getRequestURI()));
    }

    /**
     * {@code @Valid} failed -> 400 with one message per invalid field.
     *
     * @param ex      carries the BindingResult with every field error
     * @param request the current request
     * @return 400 with field errors sorted by name (several messages of one field joined by "; ")
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> invalid(MethodArgumentNotValidException ex, HttpServletRequest request) {
        // A field can break several rules at once (an empty ISBN is both blank and not a valid
        // ISBN-13). Bean Validation reports violations in no particular order, so the messages
        // of one field are sorted and joined: the response is identical on every run.
        Map<String, String> fields = ex.getBindingResult().getFieldErrors().stream()
                .collect(Collectors.groupingBy(FieldError::getField, TreeMap::new,
                        Collectors.mapping(FieldError::getDefaultMessage,
                                Collectors.collectingAndThen(Collectors.toList(), messages -> {
                                    Collections.sort(messages);
                                    return String.join("; ", messages);
                                }))));
        return respond(new ApiError(HttpStatus.BAD_REQUEST, "Validation failed", request.getRequestURI(), fields));
    }

    /**
     * Body is not JSON (or not the right JSON) -> 400.
     *
     * @param ex      the parse failure; its message is not shown because it leaks internals
     * @param request the current request
     * @return 400 with a generic message
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> unreadable(HttpMessageNotReadableException ex, HttpServletRequest request) {
        return respond(ApiError.of(HttpStatus.BAD_REQUEST, "Malformed JSON request body", request.getRequestURI()));
    }

    /**
     * {@code /api/books/abc}: "abc" cannot become a long -> 400 (not 500).
     *
     * @param ex      names the parameter and the bad value
     * @param request the current request
     * @return 400 naming the parameter
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiError> typeMismatch(MethodArgumentTypeMismatchException ex, HttpServletRequest request) {
        String message = "Parameter '" + ex.getName() + "' has an invalid value '" + ex.getValue() + "'";
        return respond(ApiError.of(HttpStatus.BAD_REQUEST, message, request.getRequestURI()));
    }

    /**
     * {@link ResponseStatusException} thrown by a controller: keep its status and reason, but
     * render it in the same {@link ApiError} shape as everything else.
     *
     * @param ex      the exception with status and reason
     * @param request the current request
     * @return the exception's status with an error body
     */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiError> status(ResponseStatusException ex, HttpServletRequest request) {
        return respond(ApiError.of(ex.getStatus(), ex.getReason(), request.getRequestURI()));
    }

    /**
     * Wraps the body in a ResponseEntity carrying the same status, always as JSON. Without the
     * explicit content type Spring negotiates one for the error too: a client that asked for CSV or
     * HTML has none that fits ApiError, this handler fails, and the 404 leaves as a 500 page.
     */
    private static ResponseEntity<ApiError> respond(ApiError body) {
        return ResponseEntity.status(body.getStatus()).contentType(MediaType.APPLICATION_JSON).body(body);
    }
}
