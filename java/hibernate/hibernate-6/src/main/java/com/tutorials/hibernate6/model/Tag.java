package com.tutorials.hibernate6.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.Table;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

/**
 * A tag such as "classic" or "java": the inverse side of the many-to-many with {@link Book}.
 *
 * <p>Tag is the one entity with an {@code IDENTITY} id (an auto-increment column), on purpose:
 * lessons 2 and 11 compare it with the {@code SEQUENCE} ids of the other entities. With IDENTITY
 * the database assigns the id during the INSERT, so Hibernate must run that INSERT as soon as you
 * call {@code persist} and cannot group tag inserts into a JDBC batch.
 *
 * <p>{@link #equals} and {@link #hashCode} use the unique name (a natural key), not the id: the id
 * is null before persist and set after, so an id-based hashCode would change while the tag sits
 * in a {@code HashSet}, and the set would lose it. {@code equals} calls {@link #getName()} on the
 * other tag, because the fields of a lazy proxy are always null.
 *
 * @author Animesh Kumar Dubey
 */
@Entity
@Table(name = "tag")
public class Tag {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 50)
    private String name;

    @ManyToMany(mappedBy = "tags")
    private Set<Book> books = new HashSet<>();

    /** Required by JPA. */
    protected Tag() {
    }

    /**
     * Creates a tag.
     *
     * @param name the unique tag name
     */
    public Tag(String name) {
        this.name = name;
    }

    /** @return the generated id, null until persisted */
    public Long getId() {
        return id;
    }

    /** @return the tag name */
    public String getName() {
        return name;
    }

    /** @return books with this tag (inverse side: changes here are not saved) */
    public Set<Book> getBooks() {
        return books;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof Tag && Objects.equals(name, ((Tag) o).getName()));
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(name);
    }

    @Override
    public String toString() {
        return "Tag[" + name + "]";
    }
}
