package com.tutorials.hibernate7.model;

import jakarta.persistence.Cacheable;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;
import org.hibernate.annotations.Cache;
import org.hibernate.annotations.CacheConcurrencyStrategy;

/**
 * A publisher. Shows an {@link Embedded} value type ({@link Address}) and is a good candidate for
 * the second-level cache (lesson 9): read often, changed rarely.
 *
 * <p>{@link Book#getPublisher()} points here with a unidirectional many-to-one: we never need
 * "all books of a publisher" as a collection, so there is no {@code @OneToMany} on this side.
 *
 * @author Animesh Kumar Dubey
 */
@Entity
@Table(name = "publisher")
@Cacheable
@Cache(usage = CacheConcurrencyStrategy.READ_WRITE)
public class Publisher {

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "publisher_seq")
    @SequenceGenerator(name = "publisher_seq", sequenceName = "publisher_seq", allocationSize = 50)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    @Embedded
    private Address address;

    /** Required by JPA. */
    protected Publisher() {
    }

    /**
     * Creates a publisher.
     *
     * @param name the name
     * @param address where it is
     */
    public Publisher(String name, Address address) {
        this.name = name;
        this.address = address;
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

    /** @return the embedded address */
    public Address getAddress() {
        return address;
    }

    @Override
    public String toString() {
        return "Publisher[" + name + "]";
    }
}
