package com.tutorials.hibernate5.model;

import javax.persistence.Column;
import javax.persistence.Convert;
import javax.persistence.Entity;
import javax.persistence.FetchType;
import javax.persistence.Id;
import javax.persistence.JoinColumn;
import javax.persistence.MapsId;
import javax.persistence.OneToOne;
import javax.persistence.Table;
import java.util.Set;
import java.util.TreeSet;

/**
 * Rarely needed details of a {@link Book}, kept in their own table: a one-to-one that shares the
 * book's primary key.
 *
 * <p>{@code @MapsId} makes {@code book_detail.book_id} both the primary key and the foreign key
 * to {@code book.id}: no extra id column, no extra sequence, and you load a detail with
 * {@code session.find(BookDetail.class, book.getId())} without any join.
 *
 * <p>Mapping a Java type the database lacks: {@link #getKeywords()} uses a portable JPA
 * {@link KeywordsConverter}, which works the same in Hibernate 5, 6 and 7. The 6 and 7 modules
 * also map a {@code Map} to the database's own JSON column with
 * {@code @JdbcTypeCode(SqlTypes.JSON)}. Hibernate 5 has no built-in JSON mapping: you would
 * write a {@code UserType} or add a library such as Hypersistence Utils, so this module leaves
 * that field out.
 *
 * @author Animesh Kumar Dubey
 */
@Entity
@Table(name = "book_detail")
public class BookDetail {

    @Id
    private Long id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @MapsId
    @JoinColumn(name = "book_id")
    private Book book;

    private int pages;

    @Column(length = 1000)
    private String summary;

    @Convert(converter = KeywordsConverter.class)
    @Column(length = 200)
    private Set<String> keywords = new TreeSet<>();

    /** Required by JPA. */
    protected BookDetail() {
    }

    /**
     * Creates the details of a book.
     *
     * @param book the book (its id becomes this row's id)
     * @param pages number of pages
     * @param summary short summary
     */
    public BookDetail(Book book, int pages, String summary) {
        this.book = book;
        this.pages = pages;
        this.summary = summary;
    }

    /** @return the shared primary key (equals the book's id once persisted) */
    public Long getId() {
        return id;
    }

    /** @return the book */
    public Book getBook() {
        return book;
    }

    /** @return number of pages */
    public int getPages() {
        return pages;
    }

    /** @return the summary */
    public String getSummary() {
        return summary;
    }

    /** @return keywords, stored by {@link KeywordsConverter} */
    public Set<String> getKeywords() {
        return keywords;
    }
}
