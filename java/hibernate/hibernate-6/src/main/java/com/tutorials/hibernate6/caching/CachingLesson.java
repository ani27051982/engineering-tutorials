package com.tutorials.hibernate6.caching;

import com.tutorials.hibernate6.model.Book;
import com.tutorials.hibernate6.model.Genre;
import com.tutorials.hibernate6.support.Library;
import com.tutorials.hibernate6.support.SampleData;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.stat.Statistics;

/**
 * Lesson 9: the first-level, second-level and query caches.
 *
 * <ul>
 *   <li><b>First-level cache</b>: the persistence context of one session (lesson 5). Always on,
 *       gone when the session closes.</li>
 *   <li><b>Second-level cache (L2)</b>: shared by every session of a SessionFactory, holds entity
 *       state by id. Opt-in per entity ({@code @Cacheable} + {@code @Cache(usage = READ_WRITE)}
 *       on {@link Book} and Publisher). Here it is JCache (JSR-107) through
 *       {@code hibernate-jcache}, backed by Caffeine; Ehcache 3, Infinispan and Hazelcast plug in
 *       the same way. It helps for data read far more often than written; with several
 *       application nodes you need a clustered or invalidating cache, or stale reads.</li>
 *   <li><b>Query cache</b>: maps a query plus its parameters to the result ids. Opt-in per query
 *       ({@code setCacheable(true)}). Any change to a table the query reads invalidates it, so it
 *       only pays off for queries over rarely changed tables.</li>
 * </ul>
 * Updates through Hibernate keep the L2 cache current. After a bulk HQL update Hibernate does not
 * know which rows changed, so it evicts all of that entity's entries; after a native SQL update it
 * does not even know the table, so it evicts every region unless you name the entity with
 * {@code addSynchronizedEntityClass}. SQL run behind Hibernate's
 * back (another application, a database script) is not seen at all.
 *
 * @author Animesh Kumar Dubey
 */
public final class CachingLesson {

    private CachingLesson() {
    }

    /**
     * Opens a library with the second-level and query caches on.
     *
     * @param name H2 database name
     * @return the library
     */
    public static Library open(String name) {
        Library library = Library.open(name, Map.of(
                AvailableSettings.USE_SECOND_LEVEL_CACHE, true,
                AvailableSettings.USE_QUERY_CACHE, true,
                AvailableSettings.CACHE_REGION_FACTORY, "jcache",
                "hibernate.javax.cache.provider", "com.github.benmanes.caffeine.jcache.spi.CaffeineCachingProvider",
                // create regions with Caffeine's defaults instead of warning about each missing one
                "hibernate.javax.cache.missing_cache_strategy", "create"));
        // The JCache CacheManager is a JVM-wide singleton that can outlive this SessionFactory;
        // start empty so a previous lesson's entries never show up as hits here.
        library.sessionFactory().getCache().evictAllRegions();
        return library;
    }

    /**
     * Loads one book in a fresh session and reports what that cost.
     *
     * @param library a library with caching on
     * @param id the book id
     * @return "statements, L2 hit/miss" text plus the price seen
     */
    public static String load(Library library, Long id) {
        library.resetCounters();
        BigDecimal price = library.fromTransaction(session -> session.find(Book.class, id).getPrice());
        Statistics stats = library.statistics();
        return stats.getPrepareStatementCount() + " SELECT, L2 hits " + stats.getSecondLevelCacheHitCount()
                + ", misses " + stats.getSecondLevelCacheMissCount() + ", price " + price;
    }

    /**
     * Runs the same cacheable query in a fresh session.
     *
     * @param library a library with caching on
     * @return statements and query-cache hits
     */
    public static String cachedQuery(Library library) {
        library.resetCounters();
        List<Book> books = library.fromTransaction(session ->
                session.createSelectionQuery("from Book b where b.genre = :genre order by b.title", Book.class)
                        .setParameter("genre", Genre.HISTORY)
                        .setCacheable(true)
                        .getResultList());
        Statistics stats = library.statistics();
        return books.size() + " books, " + stats.getPrepareStatementCount() + " SELECT, query cache hits "
                + stats.getQueryCacheHitCount() + ", misses " + stats.getQueryCacheMissCount();
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Lesson 9: caching ==");
        try (Library library = open("caching")) {
            SampleData.seed(library);
            // persist() puts new entities in the L2 cache too; start the walkthrough from cold.
            library.sessionFactory().getCache().evictAllRegions();
            Long id = library.fromTransaction(session ->
                    session.createSelectionQuery("select b.id from Book b where b.isbn = 'B01'", Long.class)
                            .getSingleResult());

            library.resetCounters();
            library.inTransaction(session -> {
                session.find(Book.class, id);
                session.find(Book.class, id);
            });
            out.println("first-level: two finds in one session -> " + library.statements() + " SELECT");
            // That find also put the book into the L2 cache; empty it to show a cold start.
            library.sessionFactory().getCache().evictAllRegions();
            out.println("second-level, session A: " + load(library, id));
            out.println("second-level, session B: " + load(library, id));

            library.inTransaction(session -> session.find(Book.class, id).setPrice(new BigDecimal("11.50")));
            out.println("after an update through Hibernate (READ_WRITE keeps the entry current): " + load(library, id));

            library.sessionFactory().getCache().evictEntityData(Book.class, id);
            out.println("after evictEntityData: " + load(library, id));

            out.println("query cache, first run: " + cachedQuery(library));
            out.println("query cache, second run: " + cachedQuery(library));

            library.inTransaction(session -> session.createMutationQuery(
                    "update Book b set b.price = b.price + 1 where b.genre = :genre")
                    .setParameter("genre", Genre.SCIENCE).executeUpdate());
            out.println("after a bulk HQL update on book: query -> " + cachedQuery(library));
            out.println("after a bulk HQL update on book: find -> " + load(library, id));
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
