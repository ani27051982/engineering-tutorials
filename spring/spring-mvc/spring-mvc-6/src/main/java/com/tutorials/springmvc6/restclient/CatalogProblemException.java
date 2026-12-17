package com.tutorials.springmvc6.restclient;

import org.springframework.http.ProblemDetail;

/**
 * Client-side exception carrying the RFC 9457 problem the server sent back, so callers can
 * branch on {@code problem().getType()} instead of parsing messages.
 *
 * @author Animesh Kumar Dubey
 */
public class CatalogProblemException extends RuntimeException {

    private final transient ProblemDetail problem;

    /**
     * @param problem the decoded problem body
     */
    public CatalogProblemException(ProblemDetail problem) {
        super(problem.getStatus() + " " + problem.getTitle() + ": " + problem.getDetail());
        this.problem = problem;
    }

    /** @return the server's problem detail */
    public ProblemDetail problem() {
        return problem;
    }
}
