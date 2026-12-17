package com.tutorials.connect.mongodb;

import java.math.BigDecimal;
import java.util.Objects;
import org.bson.codecs.pojo.annotations.BsonCreator;
import org.bson.codecs.pojo.annotations.BsonProperty;

/**
 * One book, mapped to and from BSON by the driver's POJO codec (see {@link MongoDbExample#codecs()}).
 *
 * <p>Why the annotations: the POJO codec builds an object either with a no-argument constructor plus
 * setters, or, for an immutable class like this one, with a constructor marked {@code @BsonCreator}
 * whose parameters say which field they take ({@code @BsonProperty}). Getters are used to encode.
 * The class has no {@code _id} property, so the server adds an ObjectId on insert and the codec
 * skips it on decode.
 *
 * <p>{@link BigDecimal} is stored as BSON Decimal128: 39.99 stays exactly 39.99 (a double would not).
 *
 * @author Animesh Kumar Dubey
 */
public final class Book {

    private final String isbn;
    private final String title;
    private final String author;
    private final int year;
    private final BigDecimal price;

    @BsonCreator
    public Book(@BsonProperty("isbn") String isbn, @BsonProperty("title") String title,
                @BsonProperty("author") String author, @BsonProperty("year") int year,
                @BsonProperty("price") BigDecimal price) {
        this.isbn = isbn;
        this.title = title;
        this.author = author;
        this.year = year;
        this.price = price;
    }

    public String getIsbn() {
        return isbn;
    }

    public String getTitle() {
        return title;
    }

    public String getAuthor() {
        return author;
    }

    public int getYear() {
        return year;
    }

    public BigDecimal getPrice() {
        return price;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Book b && isbn.equals(b.isbn) && title.equals(b.title) && author.equals(b.author)
                && year == b.year && price.compareTo(b.price) == 0;
    }

    @Override
    public int hashCode() {
        return Objects.hash(isbn, title, author, year, price.stripTrailingZeros());
    }

    @Override
    public String toString() {
        return "Book[isbn=" + isbn + ", title=" + title + ", author=" + author + ", year=" + year + ", price=" + price + "]";
    }
}
