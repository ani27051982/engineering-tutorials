package com.tutorials.hibernate5.lifecycle;

import com.tutorials.hibernate5.model.Author;
import com.tutorials.hibernate5.model.Book;
import com.tutorials.hibernate5.support.Library;
import com.tutorials.hibernate5.support.SampleData;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.hibernate.FlushMode;
import org.hibernate.Session;

/**
 * Lesson 5: entity states and the persistence context.
 *
 * <p>Every entity instance is in one of four states relative to a session:
 * <ul>
 *   <li><b>transient</b>: {@code new}, unknown to Hibernate, no row;</li>
 *   <li><b>managed</b> (persistent): in the session's persistence context; Hibernate tracks its
 *       changes and writes them at flush (dirty checking: no {@code update()} call needed);</li>
 *   <li><b>detached</b>: was managed, but its session closed (or it was evicted); changes are no
 *       longer tracked;</li>
 *   <li><b>removed</b>: scheduled for DELETE at flush.</li>
 * </ul>
 *
 * <p><b>persist vs merge.</b> {@code persist} makes a transient instance managed (the same
 * object) and refuses a detached one. {@code merge} copies a detached (or transient) instance's
 * state onto a managed instance and returns that one; the argument stays detached. Hibernate 5
 * also has its own older {@code save}, {@code update} and {@code saveOrUpdate}; prefer the JPA
 * methods, because 6 deprecated those and 7 removed them.
 *
 * <p><b>Flush.</b> Writing the pending changes as SQL. With {@link FlushMode#AUTO} (the default)
 * Hibernate flushes before commit and before a query that might read the changed tables, so
 * HQL and Criteria queries see your own changes (native SQL needs help, see lesson 8).
 * {@link FlushMode#COMMIT} flushes only at commit;
 * {@link FlushMode#MANUAL} only when you call {@code flush()}.
 *
 * <p><b>First-level cache.</b> Within one session, one row is one Java object: loading the same
 * id twice returns the same instance and runs one SELECT. It is per session, so it never serves
 * stale data across transactions (that is the second-level cache's job, lesson 9).
 *
 * @author Animesh Kumar Dubey
 */
public final class LifecycleLesson {

    private LifecycleLesson() {
    }

    /**
     * Walks one author through transient, managed, detached, merged and removed.
     *
     * @param library a library
     * @return one line per step
     */
    public static List<String> states(Library library) {
        List<String> steps = new ArrayList<>();
        Author author = new Author("Ursula K. Le Guin", null);
        Long id;
        try (Session session = library.sessionFactory().openSession()) {
            session.beginTransaction();
            steps.add("new: contains=" + session.contains(author) + ", id=" + author.getId() + " (transient)");
            session.persist(author);
            id = author.getId();
            steps.add("persist: contains=" + session.contains(author) + ", id assigned (managed)");
            session.getTransaction().commit();
        }
        author.setName("U. K. Le Guin"); // detached: nobody is watching
        String stored = library.fromTransaction(s -> s.find(Author.class, id).getName());
        steps.add("session closed, rename the detached object -> database still has '" + stored + "'");
        // Session.merge(Object) returns Object in Hibernate 5 (the typed version comes from JPA's
        // EntityManager), so the call needs a cast here.
        Author merged = library.fromTransaction(s -> (Author) s.merge(author));
        steps.add("merge: returns a different instance=" + (merged != author) + ", database now has '"
                + library.fromTransaction(s -> s.find(Author.class, id).getName()) + "'");
        library.inTransaction(s -> {
            Author managed = s.find(Author.class, id);
            s.remove(managed);
            steps.add("remove: contains=" + s.contains(managed) + " (removed, DELETE at flush)");
        });
        steps.add("after commit: find -> " + library.fromTransaction(s -> s.find(Author.class, id)));
        return steps;
    }

    /**
     * Changes a managed book's price without calling any update method.
     *
     * @param library a seeded library
     * @return the statements run at commit (the dirty check's UPDATE)
     */
    public static long dirtyChecking(Library library) {
        Book book = library.fromTransaction(s ->
                s.createQuery("from Book where isbn = 'B01'", Book.class).getSingleResult());
        library.resetCounters();
        library.inTransaction(s -> s.find(Book.class, book.getId()).setPrice(new BigDecimal("10.99")));
        // one SELECT (find) + one UPDATE
        return library.statements() - 1;
    }

    /**
     * Changes a title, then queries for it, under a flush mode.
     *
     * @param library a seeded library
     * @param mode the flush mode for the session
     * @return how many books the query found with the new title
     */
    public static long queryAfterChange(Library library, FlushMode mode) {
        try (Session session = library.sessionFactory().openSession()) {
            session.setHibernateFlushMode(mode);
            session.beginTransaction();
            session.createQuery("from Book where isbn = 'B02'", Book.class).getSingleResult()
                    .setTitle("Emma (" + mode + ")");
            long found = session.createQuery("select count(b) from Book b where b.title = :t", Long.class)
                    .setParameter("t", "Emma (" + mode + ")").getSingleResult();
            session.getTransaction().rollback(); // leave the data as it was
            return found;
        }
    }

    /**
     * Loads the same book twice in one session and once in another.
     *
     * @param library a seeded library
     * @return a description of identities and statements
     */
    public static String firstLevelCache(Library library) {
        Long id = library.fromTransaction(s ->
                s.createQuery("select b.id from Book b where b.isbn = 'B03'", Long.class).getSingleResult());
        library.resetCounters();
        boolean same = library.fromTransaction(s -> s.find(Book.class, id) == s.find(Book.class, id));
        long oneSession = library.statements();
        library.fromTransaction(s -> s.find(Book.class, id));
        return "same session: same instance=" + same + ", " + oneSession + " SELECT; another session: "
                + (library.statements() - oneSession) + " more SELECT";
    }

    /**
     * Calls persist with a detached instance.
     *
     * <p>Hibernate 5 reports it as a {@code javax.persistence.PersistenceException} wrapping its own
     * {@code PersistentObjectException} ("detached entity passed to persist"); Hibernate 6 throws
     * JPA's {@code EntityExistsException} directly.
     *
     * @param library a seeded library
     * @return the exception class name and the simple name of its cause
     */
    public static String persistDetached(Library library) {
        Author detached = library.fromTransaction(s ->
                s.createQuery("from Author where name = 'Charles Darwin'", Author.class).getSingleResult());
        try {
            library.inTransaction(s -> s.persist(detached));
            return "no exception";
        } catch (RuntimeException e) {
            return e.getClass().getName()
                    + (e.getCause() == null ? "" : " <- " + e.getCause().getClass().getSimpleName());
        }
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Lesson 5: entity lifecycle and the persistence context ==");
        try (Library library = Library.open("lifecycle")) {
            SampleData.seed(library);
            states(library).forEach(out::println);
            out.println("dirty checking: setPrice() on a managed book, no update call -> "
                    + dirtyChecking(library) + " UPDATE at commit");
            out.println("FlushMode.AUTO: query after a change sees it -> " + queryAfterChange(library, FlushMode.AUTO)
                    + " match");
            out.println("FlushMode.COMMIT: query after a change does not -> "
                    + queryAfterChange(library, FlushMode.COMMIT) + " matches");
            out.println("first-level cache: " + firstLevelCache(library));
            out.println("persist(detached) -> " + persistDetached(library));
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
