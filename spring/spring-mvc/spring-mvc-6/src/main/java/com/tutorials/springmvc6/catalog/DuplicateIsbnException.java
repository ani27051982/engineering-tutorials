package com.tutorials.springmvc6.catalog;

/**
 * Another book already has this ISBN; mapped to a 409 problem by the web layer.
 *
 * @author Animesh Kumar Dubey
 */
public class DuplicateIsbnException extends RuntimeException {

    private final String isbn;

    /**
     * @param isbn the ISBN that is taken
     */
    public DuplicateIsbnException(String isbn) {
        super("A book with ISBN " + isbn + " already exists");
        this.isbn = isbn;
    }

    /** @return the ISBN that is taken */
    public String isbn() {
        return isbn;
    }
}
