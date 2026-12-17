package com.tutorials.springai2.web;

import java.util.Map;
import java.util.TreeMap;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.validation.BindException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Turns validation failures into RFC 9457 problem details, so clients get a stable error format.
 *
 * <p>{@link BindException} covers both {@code @RequestBody} validation
 * ({@code MethodArgumentNotValidException} extends it) and query-parameter binding.
 *
 * @author Animesh Kumar Dubey
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    /**
     * Maps invalid input to 400 with one entry per invalid field.
     *
     * @param ex the binding/validation exception
     * @return the problem detail body
     */
    @ExceptionHandler(BindException.class)
    public ProblemDetail invalidInput(BindException ex) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Invalid request");
        // TreeMap: sorted keys, so the JSON is identical on every run (golden files compare it).
        Map<String, String> errors = new TreeMap<>();
        ex.getFieldErrors().forEach(e -> errors.put(e.getField(), e.getDefaultMessage()));
        problem.setProperty("errors", errors);
        // Observed on Boot 4 / Framework 7 (pinned by tests/regression/golden/http-problem-blank-question.json):
        // the body no longer carries "type": "about:blank" (RFC 9457's implied default) nor an
        // "instance" field, both of which the same handler produced on Boot 3.5 in spring-ai-1.
        return problem;
    }
}
