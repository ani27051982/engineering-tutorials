package com.tutorials.hibernate5.model;

import com.tutorials.hibernate5.dto.BookSummary;
import javax.persistence.Cacheable;
import javax.persistence.Column;
import javax.persistence.ColumnResult;
import javax.persistence.ConstructorResult;
import javax.persistence.Entity;
import javax.persistence.EnumType;
import javax.persistence.Enumerated;
import javax.persistence.FetchType;
import javax.persistence.GeneratedValue;
import javax.persistence.GenerationType;
import javax.persistence.Id;
import javax.persistence.JoinColumn;
import javax.persistence.JoinTable;
import javax.persistence.ManyToMany;
import javax.persistence.ManyToOne;
import javax.persistence.SequenceGenerator;
import javax.persistence.SqlResultSetMapping;
import javax.persistence.Table;
import javax.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import org.hibernate.annotations.Cache;
import org.hibernate.annotations.CacheConcurrencyStrategy;

/**
 * A book: the centre of the running Library example.
 *
 * <ul>
 *   <li>id from a database SEQUENCE with {@code allocationSize = 50}: Hibernate reserves 50 ids
 *       per round trip (the "pooled" optimizer) and can batch inserts (lesson 11);</li>
 *   <li>{@link #getAuthor()}: the owning side of the author's one-to-many, LAZY because the JPA
 *       default for to-one associations is EAGER, which loads the author with every book;</li>
 *   <li>{@link #getTags()}: the owning side of a many-to-many through the join table
 *       {@code book_tag}; a {@code Set}, because a {@code List} without an order column is a
 *       "bag" and Hibernate deletes and re-inserts every row of the join table to change it;</li>
 *   <li>{@link #getVersion()}: optimistic locking (lesson 10);</li>
 *   <li>{@code BookSummaryMapping}: maps a native SQL result to the {@link BookSummary} DTO
 *       (lesson 8).</li>
 * </ul>
 *
 * <p>{@link BookDetail} shares this book's primary key ({@code @MapsId}); Book deliberately does
 * not map the other side, because the inverse side of a one-to-one cannot be lazy without
 * bytecode enhancement and would add one query per loaded book.
 *
 * <p>equals/hashCode use the ISBN, a natural key that exists before the row does. equals reads the
 * other book through its getter: a lazy proxy's own fields are always null, and only a method call
 * reaches the real entity.
 *
 * @author Animesh Kumar Dubey
 */
@Entity
@Table(name = "book")
@Cacheable
@Cache(usage = CacheConcurrencyStrategy.READ_WRITE)
@SqlResultSetMapping(name = "BookSummaryMapping", classes = @ConstructorResult(
        targetClass = BookSummary.class,
        columns = {
            @ColumnResult(name = "title", type = String.class),
            @ColumnResult(name = "author_name", type = String.class),
            @ColumnResult(name = "price", type = BigDecimal.class)
        }))
public class Book {

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "book_seq")
    @SequenceGenerator(name = "book_seq", sequenceName = "book_seq", allocationSize = 50)
    private Long id;

    @Column(nullable = false, unique = true, length = 20)
    private String isbn;

    @Column(nullable = false, length = 200)
    private String title;

    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private Genre genre;

    /** precision/scale give DECIMAL(8,2); never use double for money. */
    @Column(precision = 8, scale = 2)
    private BigDecimal price;

    @Column(name = "published_on")
    private LocalDate publishedOn;

    /**
     * An instant in UTC. Hibernate 5 maps it to a plain TIMESTAMP and converts through the JVM's
     * time zone (set {@code hibernate.jdbc.time_zone} to pin one); Hibernate 6 maps it to a
     * timestamp WITH time zone where the database has one.
     */
    @Column(name = "added_at")
    private Instant addedAt;

    @Version
    private int version;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "author_id", nullable = false)
    private Author author;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "publisher_id")
    private Publisher publisher;

    @ManyToMany
    @JoinTable(name = "book_tag",
            joinColumns = @JoinColumn(name = "book_id"),
            inverseJoinColumns = @JoinColumn(name = "tag_id"))
    private Set<Tag> tags = new LinkedHashSet<>();

    /** Required by JPA. */
    protected Book() {
    }

    /**
     * Creates a book.
     *
     * @param isbn unique code
     * @param title the title
     * @param genre the genre
     * @param price the price
     * @param publishedOn first publication date
     */
    public Book(String isbn, String title, Genre genre, BigDecimal price, LocalDate publishedOn) {
        this.isbn = isbn;
        this.title = title;
        this.genre = genre;
        this.price = price;
        this.publishedOn = publishedOn;
    }

    /**
     * Adds a tag on both sides; only this side ({@code tags}) is written to {@code book_tag}.
     *
     * @param tag the tag
     * @return this book, for chaining
     */
    public Book addTag(Tag tag) {
        tags.add(tag);
        tag.getBooks().add(this);
        return this;
    }

    /** @return the generated id, null until persisted */
    public Long getId() {
        return id;
    }

    /** @return the ISBN */
    public String getIsbn() {
        return isbn;
    }

    /** @return the title */
    public String getTitle() {
        return title;
    }

    /** @param title new title */
    public void setTitle(String title) {
        this.title = title;
    }

    /** @return the genre */
    public Genre getGenre() {
        return genre;
    }

    /** @return the price */
    public BigDecimal getPrice() {
        return price;
    }

    /** @param price new price */
    public void setPrice(BigDecimal price) {
        this.price = price;
    }

    /** @return the publication date */
    public LocalDate getPublishedOn() {
        return publishedOn;
    }

    /** @return when the book was added to the catalogue, or null */
    public Instant getAddedAt() {
        return addedAt;
    }

    /** @param addedAt when the book was added */
    public void setAddedAt(Instant addedAt) {
        this.addedAt = addedAt;
    }

    /** @return the optimistic-lock version, incremented by every update */
    public int getVersion() {
        return version;
    }

    /** @return the author (a lazy proxy until touched) */
    public Author getAuthor() {
        return author;
    }

    /** @param author the author; prefer {@link Author#addBook} which sets both sides */
    public void setAuthor(Author author) {
        this.author = author;
    }

    /** @return the publisher or null (self-published) */
    public Publisher getPublisher() {
        return publisher;
    }

    /** @param publisher the publisher */
    public void setPublisher(Publisher publisher) {
        this.publisher = publisher;
    }

    /** @return the tags */
    public Set<Tag> getTags() {
        return tags;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof Book && Objects.equals(isbn, ((Book) o).getIsbn()));
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(isbn);
    }

    @Override
    public String toString() {
        return "Book[" + title + "]";
    }
}
