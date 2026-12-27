package com.tutorials.springmvc5.errors;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import org.springframework.http.HttpStatus;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

/**
 * The JSON error body of the failures this application handles, from annotated controllers and
 * functional routes alike. What nobody handles (an unknown URL, a wrong HTTP method, a bug) still
 * gets the servlet container's own error page.
 *
 * <p>Spring 5 has no standard error format for REST APIs (RFC 7807 "problem details" support
 * only arrived in Spring 6, see the spring-mvc-6 module), so each application invented its own
 * shape like this one. Field errors live in a {@link TreeMap} so they are always sorted by field
 * name: stable output for clients and for golden-file tests.
 *
 * @author Animesh Kumar Dubey
 */
@JsonPropertyOrder({"status", "error", "message", "path", "fieldErrors"})
@JsonInclude(JsonInclude.Include.NON_EMPTY) // leave out fieldErrors when there are none
public final class ApiError {

    private final int status;
    private final String error;
    private final String message;
    private final String path;
    private final Map<String, String> fieldErrors;

    /**
     * @param status      HTTP status
     * @param message     human-readable explanation
     * @param path        request path that failed
     * @param fieldErrors field name -> message (copied and sorted), may be empty
     */
    public ApiError(HttpStatus status, String message, String path, Map<String, String> fieldErrors) {
        this.status = status.value();
        this.error = status.getReasonPhrase(); // e.g. "Not Found"
        this.message = message;
        this.path = path;
        this.fieldErrors = Collections.unmodifiableMap(new TreeMap<>(fieldErrors));
    }

    /**
     * Error without field details.
     *
     * @param status  HTTP status
     * @param message explanation
     * @param path    request path
     * @return the error body
     */
    public static ApiError of(HttpStatus status, String message, String path) {
        return new ApiError(status, message, path, Collections.<String, String>emptyMap());
    }

    /** @return numeric status code, e.g. 404 */
    public int getStatus() {
        return status;
    }

    /** @return reason phrase, e.g. "Not Found" */
    public String getError() {
        return error;
    }

    /** @return human-readable explanation */
    public String getMessage() {
        return message;
    }

    /** @return the request path */
    public String getPath() {
        return path;
    }

    /** @return field name -> message, sorted by field name */
    public Map<String, String> getFieldErrors() {
        return fieldErrors;
    }
}
