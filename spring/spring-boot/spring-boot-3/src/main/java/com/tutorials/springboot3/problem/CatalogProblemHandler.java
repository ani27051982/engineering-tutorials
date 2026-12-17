package com.tutorials.springboot3.problem;

import java.net.URI;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Turns every Spring MVC exception into an RFC 9457 {@link ProblemDetail}, and enriches validation errors.
 *
 * <p>{@link ResponseEntityExceptionHandler} (Framework 6) already knows how to render all of Spring MVC's
 * own exceptions (unsupported media type, missing parameter, 405, unknown URL...) as problem documents.
 * Boot registers an equivalent advice by itself when {@code spring.mvc.problemdetails.enabled=true};
 * we extend the class instead so we can override single methods, which disables Boot's version.
 *
 * <p>Here only {@code MethodArgumentNotValidException} is customised: the default problem says
 * "Invalid request content." and nothing more; we add a sorted {@code errors} list.
 *
 * @author Animesh Kumar Dubey
 */
@RestControllerAdvice
public class CatalogProblemHandler extends ResponseEntityExceptionHandler {

    /** Problem type of a failed {@code @Valid}. */
    public static final URI VALIDATION_TYPE = URI.create("https://tutorials.example/problems/validation-failed");

    /**
     * Adds one "field: message" entry per violation to the problem body.
     *
     * @param ex      the validation failure
     * @param headers headers to send
     * @param status  400
     * @param request the current request
     * @return the problem response
     */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        // MethodArgumentNotValidException is itself an ErrorResponse: getBody() is its ProblemDetail.
        ProblemDetail problem = ex.getBody();
        problem.setType(VALIDATION_TYPE);
        problem.setTitle("Validation failed");
        List<String> errors = ex.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .sorted() // violation order is not defined; sorting keeps the response stable
                .toList();
        problem.setProperty("errors", errors);
        return handleExceptionInternal(ex, problem, headers, status, request);
    }
}
