package com.tutorials.springboot2.catalog;

import java.util.Collections;
import java.util.List;

/**
 * Uniform JSON error body: {@code {"status":404,"error":"not-found","message":"...","fieldErrors":[]}}.
 *
 * <p>Spring Framework 5 has no built-in standard error format (RFC 7807 {@code ProblemDetail} only
 * arrived in Framework 6 / Boot 3), so Boot 2 applications usually define a small class like this.
 * It deliberately has no timestamp and no stack trace: clients get stable, safe content.
 *
 * @author Animesh Kumar Dubey
 */
public final class ApiError {

    private final int status;
    private final String error;
    private final String message;
    private final List<String> fieldErrors;

    /**
     * @param status      HTTP status code (repeated in the body for clients that log only bodies)
     * @param error       short machine-readable code
     * @param message     human-readable message
     * @param fieldErrors "field: message" entries for validation failures, otherwise empty
     */
    public ApiError(int status, String error, String message, List<String> fieldErrors) {
        this.status = status;
        this.error = error;
        this.message = message;
        this.fieldErrors = Collections.unmodifiableList(fieldErrors);
    }

    /** @return HTTP status code */
    public int getStatus() {
        return status;
    }

    /** @return machine-readable error code */
    public String getError() {
        return error;
    }

    /** @return human-readable message */
    public String getMessage() {
        return message;
    }

    /** @return validation errors as "field: message", sorted for stable output */
    public List<String> getFieldErrors() {
        return fieldErrors;
    }
}
