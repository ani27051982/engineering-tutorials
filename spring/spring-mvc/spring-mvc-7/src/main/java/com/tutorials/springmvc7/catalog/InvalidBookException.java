package com.tutorials.springmvc7.catalog;

/**
 * Thrown by {@link BookService} when a new book breaks a business rule (blank title, malformed
 * ISBN, duplicate ISBN...). Mapped to a 400 problem response.
 *
 * <p>This module deliberately does not use Bean Validation: Spring MVC 6 covered it, and keeping
 * the checks in plain Java keeps the focus on what Spring 7 added.
 *
 * @author Animesh Kumar Dubey
 */
public class InvalidBookException extends RuntimeException {

    /**
     * @param message what is wrong, shown to the client as the problem "detail"
     */
    public InvalidBookException(String message) {
        super(message);
    }
}
