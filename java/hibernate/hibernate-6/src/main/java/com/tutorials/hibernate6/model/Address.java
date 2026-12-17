package com.tutorials.hibernate6.model;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.util.Objects;

/**
 * A value type embedded in {@link Publisher}: its three fields become three columns of the
 * {@code publisher} table (no table, no id of its own).
 *
 * <p>Embeddables model "part of" values (an address, money with currency, a date range). They
 * have no identity: two publishers at the same address hold two equal but separate copies, so
 * {@link #equals} compares the fields.
 *
 * @author Animesh Kumar Dubey
 */
@Embeddable
public class Address {

    @Column(length = 100)
    private String street;

    @Column(length = 60)
    private String city;

    @Column(length = 60)
    private String country;

    /** Required by JPA (Hibernate instantiates embeddables reflectively). */
    protected Address() {
    }

    /**
     * Creates an address.
     *
     * @param street street and number
     * @param city city
     * @param country country
     */
    public Address(String street, String city, String country) {
        this.street = street;
        this.city = city;
        this.country = country;
    }

    /** @return street and number */
    public String getStreet() {
        return street;
    }

    /** @return the city */
    public String getCity() {
        return city;
    }

    /** @return the country */
    public String getCountry() {
        return country;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Address)) {
            return false;
        }
        Address other = (Address) o;
        return Objects.equals(street, other.street) && Objects.equals(city, other.city)
                && Objects.equals(country, other.country);
    }

    @Override
    public int hashCode() {
        return Objects.hash(street, city, country);
    }

    @Override
    public String toString() {
        return street + ", " + city + ", " + country;
    }
}
