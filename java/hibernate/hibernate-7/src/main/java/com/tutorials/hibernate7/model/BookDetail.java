package com.tutorials.hibernate7.model;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Rarely needed details of a {@link Book}, kept in their own table: a one-to-one that shares the
 * book's primary key.
 *
 * <p>{@code @MapsId} makes {@code book_detail.book_id} both the primary key and the foreign key
 * to {@code book.id}: no extra id column, no extra sequence, and you load a detail with
 * {@code session.find(BookDetail.class, book.getId())} without any join.
 *
 * <p>Two ways to map a Java type the database lacks: {@link #getKeywords()} uses a portable JPA
 * {@link KeywordsConverter}; {@link #getExtra()} uses Hibernate's type system (since 6)
 * ({@code @JdbcTypeCode(SqlTypes.JSON)}), which picks the database's own JSON type (JSON on H2,
 * MySQL and Oracle 23, jsonb on PostgreSQL, nvarchar(max) on SQL Server) and serialises with Jackson.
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

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "extra_info")
    private Map<String, String> extra = new LinkedHashMap<>();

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

    /** @return free-form attributes, stored as JSON */
    public Map<String, String> getExtra() {
        return extra;
    }
}
