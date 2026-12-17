package com.tutorials.hibernate5.locking;

import com.tutorials.hibernate5.model.Book;
import com.tutorials.hibernate5.support.Library;
import com.tutorials.hibernate5.support.SampleData;
import com.tutorials.hibernate5.support.SqlLog;
import javax.persistence.LockModeType;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.util.Map;
import org.hibernate.Session;
import org.hibernate.cfg.AvailableSettings;

/**
 * Lesson 10: optimistic and pessimistic locking.
 *
 * <p><b>Optimistic</b> ({@code @Version} on {@link Book}): no lock is held while the user thinks.
 * Every UPDATE says {@code ... where id = ? and version = ?} and increments the version. If
 * another transaction changed the row in between, the UPDATE matches zero rows and Hibernate
 * throws: as {@code javax.persistence.OptimisticLockException} wrapping Hibernate's
 * {@code StaleStateException} (or its subclass {@code StaleObjectStateException}, which names
 * the entity). The fix is to reload and retry, or tell the user. It is the
 * right default for web applications: cheap, and it also catches "lost updates" across requests
 * (a detached entity merged with an old version fails the same way).
 *
 * <p><b>Pessimistic</b> ({@code LockModeType.PESSIMISTIC_WRITE}, {@code PESSIMISTIC_READ}):
 * the database locks the row ({@code select ... for update}, or {@code with (updlock, rowlock)}
 * on SQL Server) until the transaction ends. Hibernate 5 sends a plain {@code for update} on
 * PostgreSQL; Hibernate 6 switched to the weaker {@code for no key update}, which does not block
 * inserts of rows that reference the locked one. Other writers wait; other writers wait. Use it for short, hot, contended
 * updates (a counter, a stock level) and always with a timeout
 * ({@code javax.persistence.lock.timeout}, 0 means NOWAIT) to avoid waiting forever.
 *
 * <p>{@code OPTIMISTIC_FORCE_INCREMENT} bumps the version even without a change, to mark an
 * aggregate as modified when only its children changed.
 *
 * @author Animesh Kumar Dubey
 */
public final class LockingLesson {

    private LockingLesson() {
    }

    /**
     * Opens a library that records the SQL it runs.
     *
     * @param name H2 database name
     * @param log where SQL is recorded
     * @return the library
     */
    public static Library open(String name, SqlLog log) {
        return Library.open(name, Map.of(AvailableSettings.STATEMENT_INSPECTOR, log));
    }

    private static Long idOf(Library library, String isbn) {
        return library.fromTransaction(session -> session.createQuery(
                "select b.id from Book b where b.isbn = :isbn", Long.class).setParameter("isbn", isbn).getSingleResult());
    }

    /**
     * The exception and its causes, as simple class names.
     *
     * @param e an exception
     * @return e.g. {@code OptimisticLockException <- StaleObjectStateException}
     */
    public static String chain(Throwable e) {
        StringBuilder text = new StringBuilder(e.getClass().getSimpleName());
        for (Throwable cause = e.getCause(); cause != null && cause != cause.getCause(); cause = cause.getCause()) {
            text.append(" <- ").append(cause.getClass().getSimpleName());
        }
        return text.toString();
    }

    /**
     * Two sessions load the same book; B commits a change first, then A tries to commit its own.
     *
     * @param library a seeded library
     * @return the outcome of A's commit and the stored state
     */
    public static String concurrentUpdate(Library library) {
        Long id = idOf(library, "B05");
        String outcome;
        try (Session a = library.sessionFactory().openSession();
             Session b = library.sessionFactory().openSession()) {
            a.beginTransaction();
            b.beginTransaction();
            Book inA = a.find(Book.class, id);
            Book inB = b.find(Book.class, id);
            inB.setPrice(new BigDecimal("29.99"));
            b.getTransaction().commit(); // version 0 -> 1
            inA.setTitle("Java Puzzlers (2nd printing)");
            try {
                a.getTransaction().commit(); // update ... where id=? and version=0 -> 0 rows
                outcome = "A committed (unexpected)";
            } catch (RuntimeException e) {
                outcome = "A's commit failed: " + chain(e);
                if (a.getTransaction().isActive()) {
                    a.getTransaction().rollback();
                }
            }
        }
        Book stored = library.fromTransaction(session -> session.find(Book.class, id));
        return outcome + "; stored: '" + stored.getTitle() + "' " + stored.getPrice() + " version " + stored.getVersion();
    }

    /**
     * Merges a detached copy whose version is out of date.
     *
     * @param library a seeded library
     * @return the outcome
     */
    public static String staleMerge(Library library) {
        Long id = idOf(library, "B06");
        Book detached = library.fromTransaction(session -> session.find(Book.class, id));
        library.inTransaction(session -> session.find(Book.class, id).setPrice(new BigDecimal("44.99")));
        detached.setTitle("JCIP");
        try {
            library.inTransaction(session -> session.merge(detached));
            return "merge succeeded (unexpected)";
        } catch (RuntimeException e) {
            return "merge of version " + detached.getVersion() + " failed: " + chain(e);
        }
    }

    /**
     * Locks a book with {@code OPTIMISTIC_FORCE_INCREMENT} without changing it.
     *
     * @param library a seeded library
     * @return {version before, version after}
     */
    public static int[] forceIncrement(Library library) {
        Long id = idOf(library, "B07");
        int before = library.fromTransaction(session -> session.find(Book.class, id).getVersion());
        library.inTransaction(session -> session.find(Book.class, id, LockModeType.OPTIMISTIC_FORCE_INCREMENT));
        int after = library.fromTransaction(session -> session.find(Book.class, id).getVersion());
        return new int[] {before, after};
    }

    /**
     * Loads a book with a pessimistic lock and returns the SQL Hibernate generated.
     *
     * @param library a seeded library opened with {@link #open}
     * @param log the library's SQL log
     * @param mode the lock mode
     * @param properties lock hints (e.g. a timeout), may be empty
     * @return the tail of the SELECT
     */
    public static String pessimisticSql(Library library, SqlLog log, LockModeType mode, Map<String, Object> properties) {
        Long id = idOf(library, "B10");
        return library.fromTransaction(session -> {
            log.clear();
            session.find(Book.class, id, mode, properties);
            return SqlLog.tail(log.last());
        });
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Lesson 10: optimistic and pessimistic locking ==");
        SqlLog log = new SqlLog();
        try (Library library = open("locking", log)) {
            SampleData.seed(library);
            out.println("two sessions, same book: " + concurrentUpdate(library));
            out.println("detached copy, stale version: " + staleMerge(library));
            int[] versions = forceIncrement(library);
            out.println("OPTIMISTIC_FORCE_INCREMENT without changes: version " + versions[0] + " -> " + versions[1]);
            out.println("PESSIMISTIC_WRITE: " + pessimisticSql(library, log, LockModeType.PESSIMISTIC_WRITE, Map.of()));
            out.println("PESSIMISTIC_WRITE, lock.timeout=0: " + pessimisticSql(library, log,
                    LockModeType.PESSIMISTIC_WRITE, Map.of("javax.persistence.lock.timeout", 0)));
            out.println("PESSIMISTIC_READ: " + pessimisticSql(library, log, LockModeType.PESSIMISTIC_READ, Map.of()));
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
