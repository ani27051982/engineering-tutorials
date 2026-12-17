package com.tutorials.springboot4.catalog;

import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;

/**
 * A new book broke a business rule; rendered as a 400 problem detail.
 *
 * @author Animesh Kumar Dubey
 */
public class InvalidBookException extends ErrorResponseException {

    /**
     * @param detail which rule was broken
     */
    public InvalidBookException(String detail) {
        super(HttpStatus.BAD_REQUEST);
        getBody().setTitle("Invalid book");
        getBody().setDetail(detail);
    }
}
