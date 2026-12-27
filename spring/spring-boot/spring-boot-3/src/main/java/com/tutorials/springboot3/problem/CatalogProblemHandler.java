package com.tutorials.springboot3.problem;

import java.net.URI;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.RestClientException;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Turns every Spring MVC exception into an RFC 9457 {@link ProblemDetail}, enriches validation errors,
 * and answers 502 when the remote pricing service failed.
 *
 * <p>{@link ResponseEntityExceptionHandler} (Framework 6) already knows how to render all of Spring MVC's
 * own exceptions (unsupported media type, missing parameter, 405, unknown URL...) as problem documents.
 * Boot registers an equivalent advice by itself when {@code spring.mvc.problemdetails.enabled=true};
 * we extend the class instead so we can override single methods, which disables Boot's version.
 *
 * <p>Of those only {@code MethodArgumentNotValidException} is customised: the default problem says
 * "Invalid request content." and nothing more; we add a sorted {@code errors} list. Exceptions of the
 * HTTP client are not Spring MVC's own, so the base class does not know them and they need a handler here.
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

    /**
     * The pricing service gave no usable answer: 5xx, a refused request, no connection, a timeout, a body
     * that broke off. The parameter is the common parent on purpose: a timeout has no status code, so it
     * is no {@code HttpServerErrorException}. Without this handler all of them end as a plain 500 that
     * looks like a bug of ours. The caller sees no internals; the reason goes to the log.
     *
     * @param ex what the client threw
     * @return 502 Bad Gateway problem
     */
    @ExceptionHandler
    public ProblemDetail handleRemoteFailure(RestClientException ex) {
        logger.warn("No usable answer from the pricing service", ex);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY,
                "The pricing service gave no usable answer");
        problem.setTitle("Pricing service unavailable");
        return problem;
    }
}
