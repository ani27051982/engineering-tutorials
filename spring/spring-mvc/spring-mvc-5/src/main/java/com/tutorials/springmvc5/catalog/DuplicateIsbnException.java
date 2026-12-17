package com.tutorials.springmvc5.catalog;

/**
 * Thrown when a book is added (or changed) with an ISBN another book already has.
 * The web layer maps it to "409 Conflict".
 *
 * @author Animesh Kumar Dubey
 */
public class DuplicateIsbnException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * @param isbn the ISBN that is already taken
     */
    public DuplicateIsbnException(String isbn) {
        super("A book with ISBN " + isbn + " already exists");
    }
}
