package com.tutorials.springboot3.catalog;

/**
 * JSON shape of one book; a record, serialised by Jackson through its accessor methods.
 *
 * @param id            database id
 * @param isbn          normalised ISBN-13
 * @param title         title
 * @param author        author
 * @param publishedYear year of publication
 * @param copies        copies owned
 * @author Animesh Kumar Dubey
 */
public record BookResponse(Long id, String isbn, String title, String author, int publishedYear, int copies) {

    /**
     * Maps the entity to the API representation.
     *
     * @param book persisted book
     * @return the DTO
     */
    public static BookResponse from(Book book) {
        return new BookResponse(book.getId(), book.getIsbn(), book.getTitle(), book.getAuthor(),
                book.getPublishedYear(), book.getCopies());
    }
}
