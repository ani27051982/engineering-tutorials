package com.tutorials.springmvc7.database.jpa;

import java.time.LocalDate;

import com.tutorials.springmvc7.catalog.Book;
import com.tutorials.springmvc7.catalog.Genre;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.jspecify.annotations.Nullable;

/**
 * The JPA mapping of a book: one instance per row of {@code books}.
 *
 * <p>Why not the {@link Book} record itself? Records are final, with final fields and no
 * no-argument constructor, so JPA cannot use them as entities; and JPA wants a mutable object it
 * can compare at commit time ("dirty checking"). The entity stays inside the persistence
 * package; the rest of the application keeps working with the immutable record.
 *
 * <p>Gotchas this class shows:
 * <ul>
 *   <li>Column names: plain Hibernate names a column after the FIELD ({@code addedOn}). Spring
 *       Boot installs a naming strategy that would turn it into {@code added_on}; without Boot,
 *       say it with {@code @Column(name = ...)}.</li>
 *   <li>Enums: {@code @Enumerated(EnumType.STRING)} stores "SOFTWARE". The default, ORDINAL,
 *       stores 1, and reordering the enum constants would silently change every row's meaning.
 *       Hibernate 6.2+ also adds a CHECK constraint, or a native ENUM type on MySQL, from the
 *       constants.</li>
 *   <li>{@link LocalDate} maps to a SQL {@code DATE} without any converter (JPA 2.2+).</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
@Entity
@Table(name = "books")
public class BookEntity {

    /**
     * IDENTITY: the database generates the id on INSERT, exactly like the JDBC schema. Portable
     * across all five databases; the cost is that Hibernate must INSERT immediately on
     * {@code persist} to learn the id, so it cannot batch inserts (SEQUENCE can).
     * Boxed and {@code @Nullable}: there is no id before the first INSERT.
     */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private @Nullable Long id;

    @Column(nullable = false, unique = true, length = 13)
    private String isbn = "";

    @Column(nullable = false)
    private String title = "";

    /** The only optional column. */
    private @Nullable String subtitle;

    @Column(nullable = false)
    private String author = "";

    /** The field is {@code year}, the column {@code published_year} (YEAR is reserved in H2 2.x). */
    @Column(name = "published_year", nullable = false)
    private int year;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Genre genre = Genre.FICTION;

    @Column(name = "added_on", nullable = false)
    private LocalDate addedOn = LocalDate.EPOCH;

    /** For JPA only: Hibernate instantiates entities through it, then sets the fields. */
    protected BookEntity() {
    }

    /**
     * @param book the value to store; its id is ignored (the database assigns one)
     * @return a new, not yet persistent entity
     */
    static BookEntity from(Book book) {
        BookEntity entity = new BookEntity();
        entity.isbn = book.isbn();
        entity.title = book.title();
        entity.subtitle = book.subtitle();
        entity.author = book.author();
        entity.year = book.year();
        entity.genre = book.genre();
        entity.addedOn = book.addedOn();
        return entity;
    }

    /** @return an immutable snapshot for the rest of the application (call after persist) */
    Book toBook() {
        if (id == null) {
            throw new IllegalStateException("not persisted yet: no id");
        }
        return new Book(id, isbn, title, subtitle, author, year, genre, addedOn);
    }
}
