package com.tutorials.hibernate5.fetching;

import com.tutorials.hibernate5.model.Author;
import com.tutorials.hibernate5.model.Book;
import com.tutorials.hibernate5.support.Library;
import com.tutorials.hibernate5.support.SampleData;
import java.io.PrintStream;
import java.util.List;
import java.util.Map;
import org.hibernate.Hibernate;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.graph.RootGraph;
import org.hibernate.jpa.QueryHints;

/**
 * Lesson 4: when Hibernate loads associations, and the N+1 problem.
 *
 * <p><b>Lazy vs eager.</b> A lazy association is loaded when first touched (a proxy for a
 * to-one, a {@code PersistentBag}/{@code PersistentSet} for a collection); an eager one is loaded
 * with its owner, every time, whether you need it or not. JPA's defaults are EAGER for
 * {@code @ManyToOne}/{@code @OneToOne} and LAZY for collections. Make everything LAZY and fetch
 * what each use case needs in its query: HQL and Criteria cannot make an EAGER mapping
 * lazy (they load it with extra SELECTs); only a fetch graph that leaves it out can.
 *
 * <p><b>N+1.</b> Loading N authors (1 query) and then touching each author's books runs one more
 * query per author. With {@code hibernate.generate_statistics} you can count them. Three fixes:
 * <ol>
 *   <li>{@code join fetch} in the query: one SQL with a join. In Hibernate 5 the result list
 *       has one entry per joined row, so an author with two books appears twice. Write
 *       {@code select distinct}, which Hibernate 5 applies in memory, and set the hint
 *       {@code hibernate.query.passDistinctThrough=false} so the SQL itself has no
 *       {@code distinct} (it would make the database compare whole rows for nothing).
 *       Hibernate 6 removes the duplicates by itself and ignores that hint;</li>
 *   <li>an entity graph ({@code javax.persistence.fetchgraph} hint): the same join, but chosen
 *       by the caller instead of written into the query. Unlike a written {@code join fetch},
 *       the demo shows that Hibernate 5 returns each author once here;</li>
 *   <li>batch fetching ({@code hibernate.default_batch_fetch_size} or {@code @BatchSize}): still
 *       lazy, but the first touch loads the collections of several owners at once (an
 *       {@code in (...)} list; Hibernate 6 can send one array parameter instead where the database
 *       supports arrays).</li>
 * </ol>
 *
 * <p><b>LazyInitializationException.</b> A lazy association touched after its session closed
 * cannot be loaded any more. Fetch what the caller needs before closing (or return a DTO); do
 * not reach for "open session in view" or {@code hibernate.enable_lazy_load_no_trans}.
 *
 * @author Animesh Kumar Dubey
 */
public final class FetchingLesson {

    private static final String AUTHORS = "from Author a order by a.name";

    private FetchingLesson() {
    }

    /**
     * Loads every author, then touches each author's books.
     *
     * @param library a seeded library
     * @return SQL statements run (1 + number of authors)
     */
    public static long nPlusOne(Library library) {
        return library.fromTransaction(session -> {
            library.resetCounters();
            for (Author author : session.createQuery(AUTHORS, Author.class).getResultList()) {
                author.getBooks().size(); // first touch of a lazy collection: one SELECT each
            }
            return library.statements();
        });
    }

    /**
     * The same work with {@code join fetch}, without {@code distinct}.
     *
     * @param library a seeded library
     * @return {statements, entries in the result list}
     */
    public static long[] joinFetch(Library library) {
        return library.fromTransaction(session -> {
            library.resetCounters();
            List<Author> authors = session.createQuery(
                    "from Author a left join fetch a.books order by a.name", Author.class).getResultList();
            authors.forEach(author -> author.getBooks().size()); // already loaded: no SQL
            return new long[] {library.statements(), authors.size()};
        });
    }

    /**
     * {@code join fetch} with {@code distinct}, the Hibernate 5 way to get each author once.
     *
     * @param library a seeded library
     * @return {statements, entries in the result list}
     */
    public static long[] joinFetchDistinct(Library library) {
        return library.fromTransaction(session -> {
            library.resetCounters();
            List<Author> authors = session.createQuery(
                            "select distinct a from Author a left join fetch a.books order by a.name", Author.class)
                    // distinct removes duplicate references in memory; without this hint Hibernate 5
                    // also sends "select distinct" to the database, which only slows the query down.
                    .setHint(QueryHints.HINT_PASS_DISTINCT_THROUGH, false)
                    .getResultList();
            return new long[] {library.statements(), authors.size()};
        });
    }

    /**
     * The same work with a fetch graph instead of {@code join fetch}.
     *
     * @param library a seeded library
     * @return {statements, entries in the result list}
     */
    public static long[] entityGraph(Library library) {
        return library.fromTransaction(session -> {
            library.resetCounters();
            RootGraph<Author> graph = session.createEntityGraph(Author.class);
            graph.addAttributeNodes("books");
            List<Author> authors = session.createQuery(AUTHORS, Author.class)
                    .setHint("javax.persistence.fetchgraph", graph)
                    .getResultList();
            authors.forEach(author -> author.getBooks().size());
            return new long[] {library.statements(), authors.size()};
        });
    }

    /**
     * The N+1 loop again, on a library with {@code hibernate.default_batch_fetch_size=3}. Opens
     * its own library, so call it while no other library is open.
     *
     * @return statements run
     */
    public static long batchFetching() {
        try (Library library = Library.open("fetching_batch", Map.of(AvailableSettings.DEFAULT_BATCH_FETCH_SIZE, 3))) {
            SampleData.seed(library);
            return nPlusOne(library);
        }
    }

    /**
     * Loads a book and checks its lazy author proxy before and after the first touch.
     *
     * @param library a seeded library
     * @return a description of the proxy's state and the statements it took
     */
    public static String lazyProxy(Library library) {
        return library.fromTransaction(session -> {
            library.resetCounters();
            Book book = session.createQuery("from Book where isbn = 'B04'", Book.class).getSingleResult();
            boolean before = Hibernate.isInitialized(book.getAuthor());
            Long id = book.getAuthor().getId(); // the id is inside the proxy: no SQL
            long afterId = library.statements();
            String name = book.getAuthor().getName(); // anything else: one SELECT
            return "author proxy initialized=" + before + ", getId() -> " + id + " after " + afterId
                    + " statement, getName() -> " + name + " after " + library.statements() + " statements";
        });
    }

    /**
     * Touches a lazy collection after the session closed.
     *
     * @param library a seeded library
     * @return the exception class name
     */
    public static String lazyInitializationException(Library library) {
        Author detached = library.fromTransaction(session ->
                session.createQuery("from Author where name = 'Joshua Bloch'", Author.class).getSingleResult());
        try {
            detached.getBooks().size();
            return "no exception";
        } catch (RuntimeException e) {
            return e.getClass().getName();
        }
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Lesson 4: fetching ==");
        try (Library library = Library.open("fetching")) {
            SampleData.seed(library);
            out.println(lazyProxy(library));
            out.println("N+1: load " + SampleData.AUTHORS + " authors, touch each author's books -> "
                    + nPlusOne(library) + " statements");
            long[] joined = joinFetch(library);
            out.println("join fetch -> " + joined[0] + " statement, " + joined[1] + " entries for "
                    + SampleData.AUTHORS + " authors (one per joined row: duplicates in Hibernate 5)");
            long[] distinct = joinFetchDistinct(library);
            out.println("select distinct ... join fetch (passDistinctThrough=false) -> " + distinct[0]
                    + " statement, " + distinct[1] + " authors");
            long[] graph = entityGraph(library);
            out.println("entity graph (fetchgraph hint) -> " + graph[0] + " statement, " + graph[1] + " entries");
            out.println("touch a lazy collection after close -> " + lazyInitializationException(library));
        }
        // A second library only after the first is closed: on a real database both use the same
        // namespace, and the second one's create-drop would drop the first one's tables.
        out.println("batch fetching (default_batch_fetch_size=3) -> " + batchFetching() + " statements");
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
