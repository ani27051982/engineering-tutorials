package com.tutorials.springboot2.catalog;

import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Translates exceptions thrown by any controller into {@link ApiError} JSON responses.
 *
 * <p>{@code @RestControllerAdvice} = {@code @ControllerAdvice} + {@code @ResponseBody}: the handler
 * methods apply to every controller and their return values are written as JSON. Without it, Boot's
 * default {@code /error} page would answer with its own (different) body shape.
 *
 * @author Animesh Kumar Dubey
 */
@RestControllerAdvice
public class ApiErrorHandler {

    /**
     * Unknown id: 404.
     *
     * @param ex the exception thrown by the service
     * @return 404 with an {@link ApiError} body
     */
    @ExceptionHandler(BookNotFoundException.class)
    public ResponseEntity<ApiError> notFound(BookNotFoundException ex) {
        return build(HttpStatus.NOT_FOUND, "not-found", ex.getMessage(), Collections.emptyList());
    }

    /**
     * Business-rule violation: 409 for duplicates (a conflict with existing state), 400 otherwise.
     *
     * @param ex the exception thrown by the service
     * @return 400 or 409 with an {@link ApiError} body
     */
    @ExceptionHandler(InvalidBookException.class)
    public ResponseEntity<ApiError> invalid(InvalidBookException ex) {
        HttpStatus status = "duplicate-isbn".equals(ex.getCode()) ? HttpStatus.CONFLICT : HttpStatus.BAD_REQUEST;
        return build(status, ex.getCode(), ex.getMessage(), Collections.emptyList());
    }

    /**
     * {@code @Valid} failed: 400 with one "field: message" entry per violation.
     * The list is sorted because Bean Validation reports violations in no particular order, and
     * a stable order keeps the API (and our golden files) deterministic.
     *
     * @param ex raised by Spring MVC before the controller method is called
     * @return 400 with the field errors
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> validation(MethodArgumentNotValidException ex) {
        List<String> fields = ex.getBindingResult().getFieldErrors().stream()
                .map(e -> e.getField() + ": " + e.getDefaultMessage())
                .sorted()
                .collect(Collectors.toList());
        return build(HttpStatus.BAD_REQUEST, "validation-failed", "Request body is invalid", fields);
    }

    /**
     * Malformed JSON (or wrong types such as {@code "copies":"many"}): 400 instead of a 500.
     * The parser's own message is not echoed because it can contain internal class names.
     *
     * @param ex raised by the JSON message converter
     * @return 400 with a generic message
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> unreadable(HttpMessageNotReadableException ex) {
        return build(HttpStatus.BAD_REQUEST, "malformed-json", "Request body could not be read",
                Collections.emptyList());
    }

    private static ResponseEntity<ApiError> build(HttpStatus status, String code, String message, List<String> fields) {
        return ResponseEntity.status(status).body(new ApiError(status.value(), code, message, fields));
    }
}
