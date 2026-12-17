package com.tutorials.springboot3.catalog;

import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * Business-rule violation (bad check digit: 400, duplicate ISBN: 409) as a problem document.
 *
 * @author Animesh Kumar Dubey
 */
public class InvalidBookException extends ErrorResponseException {

    private static final long serialVersionUID = 1L;

    private InvalidBookException(HttpStatus status, String type, String title, String detail) {
        super(status, problem(status, type, title, detail), null);
    }

    /**
     * @param isbn the rejected ISBN
     * @return a 400 "invalid-isbn" problem
     */
    public static InvalidBookException invalidIsbn(String isbn) {
        return new InvalidBookException(HttpStatus.BAD_REQUEST, "invalid-isbn", "Invalid ISBN",
                "ISBN " + isbn + " has a wrong check digit");
    }

    /**
     * @param isbn the normalised ISBN that already exists
     * @return a 409 "duplicate-isbn" problem
     */
    public static InvalidBookException duplicate(String isbn) {
        return new InvalidBookException(HttpStatus.CONFLICT, "duplicate-isbn", "Duplicate ISBN",
                "ISBN " + isbn + " is already in the catalogue");
    }

    private static ProblemDetail problem(HttpStatus status, String type, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(URI.create("https://tutorials.example/problems/" + type));
        problem.setTitle(title);
        return problem;
    }
}
