package com.tutorials.hibernate6.support;

import com.tutorials.hibernate6.model.Address;
import com.tutorials.hibernate6.model.Author;
import com.tutorials.hibernate6.model.Book;
import com.tutorials.hibernate6.model.BookDetail;
import com.tutorials.hibernate6.model.Genre;
import com.tutorials.hibernate6.model.Publisher;
import com.tutorials.hibernate6.model.Tag;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import org.hibernate.Session;

/**
 * The library every lesson starts from: 3 publishers, 7 authors, 10 books, 6 tags (one unused)
 * and 3 book details. Always inserted in the same order, so ids and query results are the same
 * on every run and every database.
 *
 * @author Animesh Kumar Dubey
 */
public final class SampleData {

    /** Number of authors. */
    public static final int AUTHORS = 7;
    /** Number of books. */
    public static final int BOOKS = 10;
    /** Number of tags, including the unused "draft". */
    public static final int TAGS = 6;

    private SampleData() {
    }

    /**
     * Inserts the sample library in one transaction.
     *
     * @param library where to insert
     */
    public static void seed(Library library) {
        library.inTransaction(SampleData::seed);
    }

    /**
     * Inserts the sample library using an open session (the caller owns the transaction).
     *
     * @param session the session
     */
    public static void seed(Session session) {
        Publisher penguin = new Publisher("Penguin Books", new Address("80 Strand", "London", "UK"));
        Publisher addison = new Publisher("Addison-Wesley", new Address("75 Arlington Street", "Boston", "USA"));
        Publisher manning = new Publisher("Manning", new Address("20 Baldwin Road", "Shelter Island", "USA"));
        session.persist(penguin);
        session.persist(addison);
        session.persist(manning);

        Map<String, Tag> tags = new LinkedHashMap<>();
        for (String name : new String[] {"classic", "romance", "science", "java", "bestseller", "draft"}) {
            Tag tag = new Tag(name);
            session.persist(tag);
            tags.put(name, tag);
        }

        Author austen = new Author("Jane Austen", LocalDate.of(1775, 12, 16));
        Author darwin = new Author("Charles Darwin", LocalDate.of(1809, 2, 12));
        Author bloch = new Author("Joshua Bloch", LocalDate.of(1961, 8, 28));
        Author goetz = new Author("Brian Goetz", null);
        Author mihalcea = new Author("Vlad Mihalcea", null);
        Author harari = new Author("Yuval Noah Harari", LocalDate.of(1976, 2, 24));
        Author walls = new Author("Craig Walls", null);

        Book pride = book("B01", "Pride and Prejudice", Genre.FICTION, "9.99", 1813, penguin, austen, tags, "classic", "romance");
        book("B02", "Emma", Genre.FICTION, "8.50", 1815, penguin, austen, tags, "classic", "romance");
        Book origin = book("B03", "On the Origin of Species", Genre.SCIENCE, "12.00", 1859, penguin, darwin, tags, "classic", "science");
        Book effective = book("B04", "Effective Java", Genre.PROGRAMMING, "45.00", 2017, addison, bloch, tags, "java", "bestseller");
        book("B05", "Java Puzzlers", Genre.PROGRAMMING, "39.99", 2005, addison, bloch, tags, "java");
        book("B06", "Java Concurrency in Practice", Genre.PROGRAMMING, "49.99", 2006, addison, goetz, tags, "java", "bestseller");
        book("B07", "High-Performance Java Persistence", Genre.PROGRAMMING, "35.00", 2016, null, mihalcea, tags, "java");
        book("B08", "Sapiens", Genre.HISTORY, "14.99", 2014, penguin, harari, tags, "bestseller");
        book("B09", "Homo Deus", Genre.HISTORY, "16.99", 2016, penguin, harari, tags, "bestseller");
        book("B10", "Spring in Action", Genre.PROGRAMMING, "49.99", 2022, manning, walls, tags, "java");

        // cascade = ALL on Author.books: persisting the author persists its books too.
        for (Author author : new Author[] {austen, darwin, bloch, goetz, mihalcea, harari, walls}) {
            session.persist(author);
        }

        detail(session, pride, 432, "Elizabeth Bennet and Mr Darcy", "marriage", "society");
        detail(session, origin, 502, "Evolution by natural selection", "biology", "evolution");
        BookDetail java = detail(session, effective, 412, "Best practices for the Java platform", "api", "java");
        java.getExtra().put("edition", "3");
        java.getExtra().put("language", "en");
    }

    private static Book book(String isbn, String title, Genre genre, String price, int year, Publisher publisher,
                             Author author, Map<String, Tag> tags, String... tagNames) {
        Book book = new Book(isbn, title, genre, new BigDecimal(price), LocalDate.of(year, 1, 1));
        book.setPublisher(publisher);
        // A fixed instant keeps the demos deterministic; real code would use Instant.now().
        book.setAddedAt(Instant.parse("2024-01-01T09:00:00Z"));
        author.addBook(book);
        for (String tag : tagNames) {
            book.addTag(tags.get(tag));
        }
        return book;
    }

    private static BookDetail detail(Session session, Book book, int pages, String summary, String... keywords) {
        BookDetail detail = new BookDetail(book, pages, summary);
        detail.getKeywords().addAll(java.util.List.of(keywords));
        session.persist(detail);
        return detail;
    }
}
