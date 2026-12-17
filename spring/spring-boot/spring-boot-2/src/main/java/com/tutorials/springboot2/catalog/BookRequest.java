package com.tutorials.springboot2.catalog;

import javax.validation.constraints.Max;
import javax.validation.constraints.Min;
import javax.validation.constraints.NotBlank;
import javax.validation.constraints.Pattern;
import javax.validation.constraints.Size;

/**
 * Request body for {@code POST /api/books}, checked with Bean Validation before the controller runs.
 *
 * <p>Separating the API shape (this DTO) from the persistence shape ({@link Book}) means clients can
 * never set fields such as {@code id}, and the table can change without breaking the API.
 * Java 11 has no records, so this is a small JavaBean; Jackson fills it through the setters.
 *
 * @author Animesh Kumar Dubey
 */
public class BookRequest {

    /** Hyphens and spaces are allowed here; the service normalises them away. */
    @NotBlank
    @Pattern(regexp = "[0-9Xx\\- ]{10,17}", message = "must be an ISBN-10 or ISBN-13")
    private String isbn;

    @NotBlank
    @Size(max = 200)
    private String title;

    @NotBlank
    @Size(max = 100)
    private String author;

    /** Printing started around 1450; anything later than this year + 1 is a typo. */
    @Min(1450)
    @Max(2100)
    private int publishedYear;

    @Min(0)
    private int copies;

    /** Used by Jackson when it deserialises the JSON body. */
    public BookRequest() {
    }

    /**
     * Convenience constructor for tests and the seeder.
     *
     * @param isbn          ISBN as typed by a user
     * @param title         title
     * @param author        author
     * @param publishedYear year of publication
     * @param copies        copies owned
     */
    public BookRequest(String isbn, String title, String author, int publishedYear, int copies) {
        this.isbn = isbn;
        this.title = title;
        this.author = author;
        this.publishedYear = publishedYear;
        this.copies = copies;
    }

    /** @return the ISBN as sent by the client */
    public String getIsbn() {
        return isbn;
    }

    /** @param isbn the ISBN as sent by the client */
    public void setIsbn(String isbn) {
        this.isbn = isbn;
    }

    /** @return the title */
    public String getTitle() {
        return title;
    }

    /** @param title the title */
    public void setTitle(String title) {
        this.title = title;
    }

    /** @return the author */
    public String getAuthor() {
        return author;
    }

    /** @param author the author */
    public void setAuthor(String author) {
        this.author = author;
    }

    /** @return the year of publication */
    public int getPublishedYear() {
        return publishedYear;
    }

    /** @param publishedYear the year of publication */
    public void setPublishedYear(int publishedYear) {
        this.publishedYear = publishedYear;
    }

    /** @return copies owned */
    public int getCopies() {
        return copies;
    }

    /** @param copies copies owned */
    public void setCopies(int copies) {
        this.copies = copies;
    }
}
