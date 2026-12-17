package com.tutorials.hibernate5.mapping;

import com.tutorials.hibernate5.model.Author;
import com.tutorials.hibernate5.model.Book;
import com.tutorials.hibernate5.model.BookDetail;
import com.tutorials.hibernate5.model.Genre;
import com.tutorials.hibernate5.model.Tag;
import com.tutorials.hibernate5.support.Library;
import com.tutorials.hibernate5.support.SampleData;
import com.tutorials.hibernate5.support.Schema;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Lesson 2: how a class becomes a table.
 *
 * <ul>
 *   <li><b>{@code @Entity}, {@code @Table}, {@code @Column}</b>: names, lengths, nullability,
 *       precision. See {@link Book} and the column list this demo reads back from the database.</li>
 *   <li><b>Ids</b>: {@code SEQUENCE} (Book, Author, Publisher) vs {@code IDENTITY} (Tag). With a
 *       sequence Hibernate gets ids before the INSERT (50 at a time with the pooled optimizer) and
 *       can delay and batch inserts. With IDENTITY the database creates the id during the INSERT,
 *       so {@code persist} must run the INSERT at once and inserts can never be batched. MySQL
 *       has no sequences: Hibernate emulates {@code SEQUENCE} with a one-row table
 *       ({@code book_seq}), which costs a locked read and update per allocation, so IDENTITY is
 *       the usual choice there. {@code GenerationType.AUTO} picks SEQUENCE where the database
 *       supports it. In Hibernate 5, {@code AUTO} with no generator uses one shared
 *       {@code hibernate_sequence} for every entity (6 changed that to one {@code <entity>_seq}
 *       per entity), which is why the entities here name their generators explicitly.</li>
 *   <li><b>Enums</b>: {@code @Enumerated(STRING)} stores the name in a plain varchar. Hibernate 5
 *       adds no check constraint (6.2+ does, and uses a native ENUM on MySQL).</li>
 *   <li><b>Embeddables</b>: {@link com.tutorials.hibernate5.model.Address} becomes three columns
 *       of {@code publisher}.</li>
 *   <li><b>java.time</b>: {@code LocalDate} to DATE, {@code Instant} to a plain TIMESTAMP written
 *       in the JVM's time zone (Hibernate 6 moved Instant to a timestamp with time zone). Set
 *       {@code hibernate.jdbc.time_zone=UTC} in Hibernate 5 if your servers do not all share one
 *       time zone.</li>
 *   <li><b>Custom types</b>: a JPA {@code AttributeConverter} (keywords), see {@link BookDetail}.
 *       Hibernate 5 has no built-in JSON mapping; 6 added {@code @JdbcTypeCode(SqlTypes.JSON)}.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class MappingLesson {

    private MappingLesson() {
    }

    /**
     * Persists three tags (IDENTITY) and an author with three books (SEQUENCE) and counts the SQL
     * statements that ran before and at flush.
     *
     * @param library an empty library
     * @return {tag statements before flush, book statements before flush, statements at flush}
     */
    public static long[] identityVersusSequence(Library library) {
        return library.fromTransaction(session -> {
            library.resetCounters();
            for (String name : new String[] {"red", "green", "blue"}) {
                session.persist(new Tag(name));
            }
            long tagStatements = library.statements();

            Author author = new Author("Ada Lovelace", LocalDate.of(1815, 12, 10));
            for (int i = 1; i <= 3; i++) {
                author.addBook(new Book("ID" + i, "Notes " + i, Genre.SCIENCE, new BigDecimal("1.00"),
                        LocalDate.of(1843, 1, 1)));
            }
            session.persist(author); // cascades to the three books
            long bookStatements = library.statements() - tagStatements;

            session.flush();
            long flushStatements = library.statements() - tagStatements - bookStatements;
            return new long[] {tagStatements, bookStatements, flushStatements};
        });
    }

    /**
     * Reads the stored values of the enum and converter columns with plain JDBC.
     *
     * @param library a seeded library
     * @return raw column values of book B04 and its detail
     */
    public static List<String> rawColumns(Library library) {
        return library.fromTransaction(session -> session.doReturningWork(connection -> {
            List<String> raw = new ArrayList<>();
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("select b.genre, d.keywords from book b "
                         + "join book_detail d on d.book_id = b.id where b.isbn = 'B04'")) {
                rs.next();
                raw.add("genre='" + rs.getString(1) + "'");
                raw.add("keywords='" + rs.getString(2) + "'");
            }
            return raw;
        }));
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Lesson 2: entities and mapping ==");
        try (Library library = Library.open("mapping")) {
            out.println("dialect: " + library.dialectName());
            long[] counts = identityVersusSequence(library);
            out.println("persist 3 tags (IDENTITY): " + counts[0] + " statements ran at once (the INSERTs)");
            out.println("persist author + 3 books (SEQUENCE): " + counts[1]
                    + " statements before flush (sequence calls only, ids already known)");
            out.println("flush: " + counts[2] + " INSERTs");
        }
        // Hibernate 5 has no SchemaManager (6.2 added truncateMappedObjects()), so the second part
        // simply starts a fresh library. On a real database the first one has dropped its tables
        // by now (create-drop), so the two never share the namespace at the same time.
        try (Library library = Library.open("mapping_seeded")) {
            SampleData.seed(library);
            library.inTransaction(session -> {
                out.println("table book: " + Schema.columns(session, "book"));
                out.println("table publisher (embedded Address): " + Schema.columns(session, "publisher"));
                out.println("table book_detail: " + Schema.columns(session, "book_detail"));
            });
            out.println("stored values: " + rawColumns(library));
            library.inTransaction(session -> {
                Book book = session.createQuery("from Book where isbn = 'B04'", Book.class).getSingleResult();
                BookDetail detail = session.find(BookDetail.class, book.getId());
                out.println("read back: " + book.getTitle() + ", genre " + book.getGenre() + ", price "
                        + book.getPrice() + ", published " + book.getPublishedOn() + ", added " + book.getAddedAt());
                out.println("detail id = book id: " + detail.getId().equals(book.getId()) + ", keywords "
                        + detail.getKeywords());
            });
        }
    }

    /**
     * Runs the demo on the console.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
