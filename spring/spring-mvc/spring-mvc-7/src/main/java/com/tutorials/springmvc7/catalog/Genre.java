package com.tutorials.springmvc7.catalog;

/**
 * The shelf a book belongs on.
 *
 * <p>In JSON a genre is written in lower case ("software", not "SOFTWARE"). That mapping is not
 * done here with annotations but by the Jackson 3 module in
 * {@code com.tutorials.springmvc7.jackson3}, to show how custom (de)serializers are written in
 * Jackson 3.
 *
 * @author Animesh Kumar Dubey
 */
public enum Genre {
    /** Novels and short stories. */
    FICTION,
    /** Programming and software engineering. */
    SOFTWARE,
    /** History and biography. */
    HISTORY
}
