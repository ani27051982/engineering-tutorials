package com.tutorials.springmvc7.problem;

import java.net.URI;

import org.jspecify.annotations.Nullable;

import org.springframework.http.HttpRequest;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponse;

/**
 * Fills the problem's {@code instance} member with the request path.
 *
 * <p>Why this exists: until Spring 7.0 the framework set {@code instance} to the request path
 * automatically. Spring 7.1 stopped doing that (the path can leak internal details, and
 * {@code instance} is meant to identify the occurrence, which only the application knows how to
 * do). Applications that want it back register an {@link ErrorResponse.Interceptor}, which sees
 * every {@link ProblemDetail} just before it is written. The request-aware
 * {@code handleError(detail, errorResponse, request)} variant is itself new in 7.1.
 *
 * @author Animesh Kumar Dubey
 */
public class InstanceInterceptor implements ErrorResponse.Interceptor {

    @Override
    public void handleError(ProblemDetail detail, @Nullable ErrorResponse errorResponse) {
        // Not called by Spring MVC 7.1, which uses the request-aware variant below; required by
        // the interface. Nothing to do without the request.
    }

    @Override
    public void handleError(ProblemDetail detail, @Nullable ErrorResponse errorResponse, HttpRequest request) {
        if (detail.getInstance() == null) {
            // Path only (no host, no query string): stable, and free of user input such as tokens.
            detail.setInstance(URI.create(request.getURI().getRawPath()));
        }
    }
}
