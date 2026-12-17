package com.tutorials.springboot4.catalog;

import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;

/**
 * Unknown book id. As an {@link ErrorResponseException} it carries its own RFC 9457 problem
 * detail, which Boot's problem-details support ({@code spring.mvc.problemdetails.enabled}) renders
 * as {@code application/problem+json} without any handler code.
 *
 * @author Animesh Kumar Dubey
 */
public class BookNotFoundException extends ErrorResponseException {

    /**
     * @param id the id that was looked up
     */
    public BookNotFoundException(long id) {
        super(HttpStatus.NOT_FOUND);
        getBody().setTitle("Book not found");
        getBody().setDetail("Book " + id + " does not exist");
        getBody().setProperty("bookId", id);
    }
}
