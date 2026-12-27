package com.tutorials.hibernate7.batching;

import com.tutorials.hibernate7.model.Author;
import com.tutorials.hibernate7.model.Book;
import com.tutorials.hibernate7.model.BookDetail;
import com.tutorials.hibernate7.model.Genre;
import com.tutorials.hibernate7.model.Tag;
import com.tutorials.hibernate7.support.JdbcCounts;
import com.tutorials.hibernate7.support.Library;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.hibernate.Session;
import org.hibernate.StatelessSession;
import org.hibernate.cfg.AvailableSettings;

/**
 * Lesson 11: writing many rows efficiently.
 *
 * <ul>
 *   <li><b>{@code hibernate.jdbc.batch_size}</b>: group up to N INSERT/UPDATE/DELETE statements of
 *       the same SQL into one JDBC batch (one round trip). Off (0) by default. 10 to 50 is
 *       typical.</li>
 *   <li><b>IDENTITY ids disable insert batching</b>: Hibernate needs each generated key back
 *       before it can go on, so it inserts one by one. Use SEQUENCE ids for bulk inserts.</li>
 *   <li><b>{@code hibernate.order_inserts} / {@code order_updates}</b>: a batch only holds one
 *       statement shape, so interleaved book/detail inserts break it into many tiny batches;
 *       ordering groups them by table first.</li>
 *   <li><b>flush() and clear() every batch_size entities</b>: otherwise every saved entity stays
 *       in the persistence context, memory grows and each flush dirty-checks them all again.</li>
 *   <li><b>{@link StatelessSession}</b>: no persistence context (so no first-level cache), no dirty
 *       checking, no cascades; for ETL-style work. Since Hibernate 7 it does read and fill the
 *       second-level cache; bypass it with {@code setCacheMode(CacheMode.IGNORE)}. Hibernate 7 also
 *       changed its batching:
 *       {@code insert()} now runs each statement at once and ignores
 *       {@code hibernate.jdbc.batch_size} (Hibernate 6.6 batched them). Ask for a batch
 *       explicitly with {@code insertMultiple(List)} (also {@code updateMultiple},
 *       {@code deleteMultiple}, {@code upsertMultiple}) or {@code setJdbcBatchSize(n)}.</li>
 * </ul>
 * Batching is a JDBC feature, so it depends on the driver too: MySQL Connector/J needs
 * {@code rewriteBatchedStatements=true} (see Db) to turn a batch into one multi-row INSERT, and
 * PostgreSQL's driver has {@code reWriteBatchedInserts=true}.
 *
 * @author Animesh Kumar Dubey
 */
public final class BatchingLesson {

    /** The JDBC batch size every library in this lesson uses. */
    public static final int BATCH_SIZE = 20;

    private BatchingLesson() {
    }

    /**
     * Opens a library with batching on.
     *
     * @param name H2 database name
     * @param orderInserts whether to set {@code hibernate.order_inserts}
     * @return the library
     */
    public static Library open(String name, boolean orderInserts) {
        Map<String, Object> settings = new HashMap<>();
        settings.put(AvailableSettings.STATEMENT_BATCH_SIZE, BATCH_SIZE);
        settings.put(AvailableSettings.ORDER_INSERTS, orderInserts);
        settings.put(AvailableSettings.ORDER_UPDATES, true);
        return Library.open(name, settings);
    }

    private static Book newBook(int i) {
        return new Book(String.format("N%04d", i), "Volume " + i, Genre.HISTORY, new BigDecimal("5.00"),
                LocalDate.of(2000, 1, 1));
    }

    /**
     * Inserts books for one author, flushing and clearing every {@code clearEvery} books.
     *
     * @param library a batching library
     * @param count how many books
     * @param clearEvery flush/clear interval, or 0 for never
     * @return {JDBC counts, largest number of entities the session held}
     */
    public static Object[] insertBooks(Library library, int count, int clearEvery) {
        library.resetCounters();
        int largest = library.fromTransaction(session -> {
            Author author = new Author("Batch Author " + count + "/" + clearEvery, null);
            session.persist(author);
            int max = 0;
            for (int i = 1; i <= count; i++) {
                Book book = newBook(clearEvery * 1000 + i);
                book.setAuthor(author); // set the owning side only: Author.books is not needed here
                session.persist(book);
                max = Math.max(max, session.getStatistics().getEntityCount());
                if (clearEvery > 0 && i % clearEvery == 0) {
                    session.flush(); // send this batch
                    session.clear(); // and forget the entities
                    author = session.getReference(Author.class, author.getId());
                }
            }
            return max;
        });
        return new Object[] {JdbcCounts.of(library), largest};
    }

    /**
     * Inserts tags, whose id is IDENTITY.
     *
     * @param library a batching library
     * @param count how many tags
     * @return JDBC counts
     */
    public static JdbcCounts insertTags(Library library, int count) {
        library.resetCounters();
        library.inTransaction(session -> {
            for (int i = 1; i <= count; i++) {
                session.persist(new Tag("bulk-" + i));
            }
        });
        return JdbcCounts.of(library);
    }

    /**
     * Inserts book, detail, book, detail ... and counts the batches.
     *
     * @param library a batching library (with or without order_inserts)
     * @param pairs how many book/detail pairs
     * @return JDBC counts
     */
    public static JdbcCounts insertInterleaved(Library library, int pairs) {
        library.resetCounters();
        library.inTransaction(session -> {
            Author author = new Author("Interleaved", null);
            session.persist(author);
            for (int i = 1; i <= pairs; i++) {
                Book book = newBook(90_000 + i);
                book.setAuthor(author);
                session.persist(book);
                session.persist(new BookDetail(book, 100 + i, "detail " + i));
            }
        });
        return JdbcCounts.of(library);
    }

    /**
     * Changes the price of every book in one flush.
     *
     * @param library a library holding books
     * @return JDBC counts of the updates (the SELECT is counted as one execution)
     */
    public static JdbcCounts updateAll(Library library) {
        library.resetCounters();
        library.inTransaction(session -> {
            List<Book> books = session.createSelectionQuery("from Book", Book.class).getResultList();
            books.forEach(book -> book.setPrice(book.getPrice().add(BigDecimal.ONE)));
        });
        return JdbcCounts.of(library);
    }

    /**
     * Inserts books with a StatelessSession.
     *
     * @param library a batching library
     * @param count how many books
     * @return JDBC counts
     */
    public static JdbcCounts statelessInsert(Library library, int count) {
        library.resetCounters();
        try (StatelessSession session = library.sessionFactory().openStatelessSession()) {
            session.beginTransaction();
            Author author = new Author("Stateless Author", null);
            session.insert(author); // no cascade: every entity is inserted explicitly
            for (int i = 1; i <= count; i++) {
                Book book = newBook(80_000 + i);
                book.setAuthor(author);
                session.insert(book);
            }
            session.getTransaction().commit();
        }
        return JdbcCounts.of(library);
    }

    /**
     * Inserts books with a StatelessSession in one {@code insertMultiple} call (Hibernate 7).
     *
     * @param library a batching library
     * @param count how many books
     * @return JDBC counts
     */
    public static JdbcCounts statelessInsertMultiple(Library library, int count) {
        library.resetCounters();
        try (StatelessSession session = library.sessionFactory().openStatelessSession()) {
            session.beginTransaction();
            Author author = new Author("Stateless Author (multiple)", null);
            session.insert(author);
            List<Book> books = new ArrayList<>();
            for (int i = 1; i <= count; i++) {
                Book book = newBook(70_000 + i);
                book.setAuthor(author);
                books.add(book);
            }
            session.insertMultiple(books);
            session.getTransaction().commit();
        }
        return JdbcCounts.of(library);
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Lesson 11: batching ==");
        out.println("hibernate.jdbc.batch_size=" + BATCH_SIZE + ", order_inserts, order_updates");
        try (Library library = open("batching", true)) {
            Object[] cleared = insertBooks(library, 50, BATCH_SIZE);
            out.println("50 books, flush+clear every 20: " + cleared[0] + "; session held at most " + cleared[1]
                    + " entities");
            Object[] kept = insertBooks(library, 50, 0);
            out.println("50 books, never cleared: " + kept[0] + "; session held at most " + kept[1] + " entities");
            out.println("30 tags (IDENTITY ids): " + insertTags(library, 30));
            out.println("update 100 books in one flush: " + updateAll(library));
            out.println("StatelessSession insert(), 30 books (not batched in Hibernate 7): "
                    + statelessInsert(library, 30));
            out.println("StatelessSession insertMultiple(), 30 books: " + statelessInsertMultiple(library, 30));
        }
        try (Library unordered = open("batching_unordered", false)) {
            out.println("10 book+detail pairs, order_inserts=false: " + insertInterleaved(unordered, 10));
        }
        try (Library ordered = open("batching_ordered", true)) {
            out.println("10 book+detail pairs, order_inserts=true: " + insertInterleaved(ordered, 10));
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
