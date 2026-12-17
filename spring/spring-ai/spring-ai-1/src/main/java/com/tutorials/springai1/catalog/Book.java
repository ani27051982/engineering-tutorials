package com.tutorials.springai1.catalog;

/**
 * One book of the library catalogue: the domain object every AI feature talks about.
 *
 * <p>A Java record keeps the example short: it is immutable, has value equality and Jackson
 * serialises it to JSON without any annotation, which matters because tool results and
 * structured output are exchanged with the model as JSON.
 *
 * @param id        stable identifier used in URLs and document ids (for example {@code dune})
 * @param title     display title
 * @param author    author name as printed on the cover
 * @param year      year of first publication
 * @param genre     one lower-case genre (science fiction, fantasy, mystery, ...)
 * @param summary   one-sentence blurb, also indexed for semantic search
 * @param copies    number of copies the library owns
 * @param available number of copies currently on the shelf
 * @author Animesh Kumar Dubey
 */
public record Book(String id, String title, String author, int year, String genre, String summary,
                   int copies, int available) {

    /**
     * Short human-readable label used in assistant replies, e.g. {@code Dune by Frank Herbert (1965)}.
     *
     * @return title, author and year in one line
     */
    public String label() {
        return title + " by " + author + " (" + year + ")";
    }
}
