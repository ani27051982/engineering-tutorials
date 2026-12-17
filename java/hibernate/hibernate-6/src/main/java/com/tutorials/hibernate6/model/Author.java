package com.tutorials.hibernate6.model;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * An author and the books they wrote: the inverse ({@code mappedBy}) side of a bidirectional
 * one-to-many / many-to-one.
 *
 * <p>{@link Book#getAuthor()} owns the relationship (its table holds the foreign key
 * {@code author_id}); {@link #getBooks()} is a read-side mirror that Hibernate never writes.
 * {@link #addBook} and {@link #removeBook} keep both sides in step, which is the usual way to
 * avoid "I added it to the list but nothing was saved".
 *
 * <p>{@code cascade = ALL} makes persist/merge/remove flow from the author to its books, and
 * {@code orphanRemoval = true} deletes a book that is removed from the list (lesson 3).
 *
 * @author Animesh Kumar Dubey
 */
@Entity
@Table(name = "author")
public class Author {

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "author_seq")
    @SequenceGenerator(name = "author_seq", sequenceName = "author_seq", allocationSize = 50)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    /** java.time types map directly (LocalDate to DATE); no @Temporal needed since JPA 2.2. */
    @Column(name = "born_on")
    private LocalDate bornOn;

    @OneToMany(mappedBy = "author", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("title")
    private List<Book> books = new ArrayList<>();

    /** Required by JPA. */
    protected Author() {
    }

    /**
     * Creates an author.
     *
     * @param name full name
     * @param bornOn date of birth, or null if unknown
     */
    public Author(String name, LocalDate bornOn) {
        this.name = name;
        this.bornOn = bornOn;
    }

    /**
     * Adds a book and sets its owning side ({@link Book#setAuthor}), which is what Hibernate saves.
     *
     * @param book the book
     * @return this author, for chaining
     */
    public Author addBook(Book book) {
        books.add(book);
        book.setAuthor(this);
        return this;
    }

    /**
     * Removes a book from the list; with orphanRemoval the book row is deleted at flush.
     *
     * @param book the book
     */
    public void removeBook(Book book) {
        books.remove(book);
        book.setAuthor(null);
    }

    /** @return the generated id, null until persisted */
    public Long getId() {
        return id;
    }

    /** @return the name */
    public String getName() {
        return name;
    }

    /** @param name new name */
    public void setName(String name) {
        this.name = name;
    }

    /** @return date of birth or null */
    public LocalDate getBornOn() {
        return bornOn;
    }

    /** @return the books, ordered by title when loaded (a lazy collection) */
    public List<Book> getBooks() {
        return books;
    }

    @Override
    public String toString() {
        return "Author[" + name + "]";
    }
}
