package com.tutorials.hibernate5.hql;

import com.tutorials.hibernate5.dto.AuthorStats;
import com.tutorials.hibernate5.dto.BookSummary;
import com.tutorials.hibernate5.model.Book;
import com.tutorials.hibernate5.model.Genre;
import com.tutorials.hibernate5.support.Library;
import com.tutorials.hibernate5.support.SampleData;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Lesson 6: HQL, Hibernate's object query language (a superset of JPQL).
 *
 * <p>HQL talks about entities and their fields ({@code Book}, {@code b.author.name}), never
 * tables and columns, and Hibernate translates it into the dialect's SQL. Hibernate 5 parses HQL
 * with its "classic" ANTLR 2 translator, and Criteria queries are first rendered to JPQL text and
 * then parsed the same way. That translator knows a fixed, small set of functions: no
 * {@code listagg}, no window functions, no {@code union}, no subqueries in {@code from}. Reach
 * for native SQL (lesson 8) or a custom {@code SQLFunction} for those. Hibernate 6 replaced the
 * engine with the "semantic query model" (SQM) and added all of them; see
 * {@link #tagsPerBook} for the workaround 5 needs.
 *
 * <ul>
 *   <li><b>Parameters</b>: always bind values ({@code :genre} or {@code ?1}), never concatenate
 *       them: binding prevents SQL injection and lets the database reuse the plan.</li>
 *   <li><b>Projections</b>: {@code select new BookSummary(...)} fills a DTO directly; no
 *       managed entities, no dirty checking.</li>
 *   <li><b>Joins</b>: implicit ({@code b.author.name}, an inner join) or explicit
 *       ({@code join b.publisher p}, {@code left join} to keep rows without a match).</li>
 *   <li><b>Pagination</b>: {@code setFirstResult/setMaxResults} become the dialect's
 *       {@code offset/fetch}, {@code limit} or {@code top}. Always order the
 *       query you page, by something unique at the end ({@code b.title, b.id}): among equal titles
 *       the database may pick another order each time, so a row can show on two pages or on none.</li>
 *   <li><b>Bulk update/delete</b>: one SQL statement for many rows. They bypass the persistence
 *       context (loaded entities keep their old values; refresh or clear), cascades and
 *       {@code @Version} (unless you write {@code update versioned}).</li>
 * </ul>
 * In Hibernate 5 one {@code createQuery} serves selects and bulk statements alike; a select run
 * with {@code executeUpdate} fails only at run time. Hibernate 6 added {@code createSelectionQuery}
 * and {@code createMutationQuery} to catch that when the query is created.
 *
 * @author Animesh Kumar Dubey
 */
public final class HqlLesson {

    private HqlLesson() {
    }

    /**
     * Titles of one genre, with a named parameter.
     *
     * @param library a seeded library
     * @param genre the genre
     * @return titles in alphabetical order
     */
    public static List<String> titlesByGenre(Library library, Genre genre) {
        return library.fromTransaction(session -> session.createQuery(
                        "select b.title from Book b where b.genre = :genre order by b.title", String.class)
                .setParameter("genre", genre)
                .getResultList());
    }

    /**
     * Books cheaper than a price, with a positional parameter.
     *
     * @param library a seeded library
     * @param maxPrice exclusive upper bound
     * @return titles, cheapest first
     */
    public static List<String> cheaperThan(Library library, BigDecimal maxPrice) {
        return library.fromTransaction(session -> session.createQuery(
                        "select b.title from Book b where b.price < ?1 order by b.price, b.title", String.class)
                .setParameter(1, maxPrice)
                .getResultList());
    }

    /**
     * Projects every programming book into a DTO (an implicit join through {@code b.author}).
     *
     * @param library a seeded library
     * @return summaries, most expensive first
     */
    public static List<BookSummary> programmingSummaries(Library library) {
        return library.fromTransaction(session -> session.createQuery(
                "select new com.tutorials.hibernate5.dto.BookSummary(b.title, b.author.name, b.price) "
                        + "from Book b where b.genre = :genre order by b.price desc, b.title", BookSummary.class)
                .setParameter("genre", Genre.PROGRAMMING)
                .getResultList());
    }

    /**
     * Books without a publisher: an explicit left join and an is-null test.
     *
     * @param library a seeded library
     * @return "title (author)" lines
     */
    public static List<String> selfPublished(Library library) {
        return library.fromTransaction(session -> session.createQuery(
                        "select b.title || ' (' || a.name || ')' from Book b join b.author a "
                                + "left join b.publisher p where p is null order by b.title", String.class)
                .getResultList());
    }

    /**
     * Count and average per author, only authors with more than one book.
     *
     * @param library a seeded library
     * @return one row per author
     */
    public static List<AuthorStats> prolificAuthors(Library library) {
        return library.fromTransaction(session -> session.createQuery(
                "select new com.tutorials.hibernate5.dto.AuthorStats(a.name, count(b), avg(b.price)) "
                        + "from Author a join a.books b group by a.name having count(b) > 1 order by a.name",
                AuthorStats.class).getResultList());
    }

    /**
     * One page of titles.
     *
     * @param library a seeded library
     * @param page zero-based page number
     * @param size page size
     * @return the titles on that page
     */
    public static List<String> page(Library library, int page, int size) {
        return library.fromTransaction(session -> session.createQuery(
                        "select b.title from Book b order by b.title, b.id", String.class)
                .setFirstResult(page * size)
                .setMaxResults(size)
                .getResultList());
    }

    /**
     * Raises the price of every history book by 10% in one UPDATE, while one of them is loaded.
     *
     * @param library a seeded library
     * @return {rows updated, price of the loaded entity, price after refresh}
     */
    public static String[] bulkUpdate(Library library) {
        return library.fromTransaction(session -> {
            Book sapiens = session.createQuery("from Book where isbn = 'B08'", Book.class).getSingleResult();
            int rows = session.createQuery("update Book b set b.price = b.price * :factor where b.genre = :genre")
                    .setParameter("factor", new BigDecimal("1.10"))
                    .setParameter("genre", Genre.HISTORY)
                    .executeUpdate();
            String stale = sapiens.getPrice().toPlainString();
            session.refresh(sapiens);
            return new String[] {Integer.toString(rows), stale, sapiens.getPrice().setScale(2).toPlainString()};
        });
    }

    /**
     * Deletes every tag no book uses.
     *
     * <p>The obvious {@code delete from Tag t where t.books is empty} works on H2, PostgreSQL,
     * Oracle and SQL Server, but fails on MySQL: Hibernate first deletes the tags' rows from the
     * join table with a subquery that reads that same join table, and MySQL refuses a DELETE whose
     * subquery reads its target (error 1093). Selecting the ids first is portable.
     *
     * @param library a seeded library
     * @return rows deleted
     */
    public static int deleteUnusedTags(Library library) {
        return library.fromTransaction(session -> {
            List<Long> unused = session.createQuery(
                    "select t.id from Tag t where t.books is empty", Long.class).getResultList();
            return unused.isEmpty() ? 0 : session.createQuery("delete from Tag t where t.id in :ids")
                    .setParameter("ids", unused)
                    .executeUpdate();
        });
    }

    /**
     * Tag names per book, comma-separated.
     *
     * <p>Hibernate 6 writes this as one HQL query with {@code listagg(...) within group (...)}
     * and renders it as LISTAGG, string_agg, GROUP_CONCAT or STRING_AGG for each database.
     * Hibernate 5's HQL has no string aggregation, so the portable way is to select the
     * (title, tag) pairs in order and group them in Java. One query either way; the database
     * just sends a row per tag instead of a row per book.
     *
     * @param library a seeded library
     * @return "title: tag,tag" lines for the programming books
     */
    public static List<String> tagsPerBook(Library library) {
        List<Object[]> pairs = library.fromTransaction(session -> session.createQuery(
                        "select b.title, t.name from Book b join b.tags t where b.genre = :genre "
                                + "order by b.title, t.name", Object[].class)
                .setParameter("genre", Genre.PROGRAMMING)
                .getResultList());
        Map<String, List<String>> byTitle = new LinkedHashMap<>();
        for (Object[] pair : pairs) {
            byTitle.computeIfAbsent((String) pair[0], title -> new ArrayList<>()).add((String) pair[1]);
        }
        return byTitle.entrySet().stream()
                .map(entry -> entry.getKey() + ": " + String.join(",", entry.getValue()))
                .collect(Collectors.toList());
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Lesson 6: HQL / JPQL ==");
        try (Library library = Library.open("hql")) {
            SampleData.seed(library);
            out.println("named parameter, genre = HISTORY: " + titlesByGenre(library, Genre.HISTORY));
            out.println("positional parameter, price < 10: " + cheaperThan(library, new BigDecimal("10")));
            out.println("select new BookSummary(...):");
            programmingSummaries(library).forEach(summary -> out.println("  " + summary));
            out.println("left join, no publisher: " + selfPublished(library));
            out.println("group by / having count > 1: " + prolificAuthors(library).stream()
                    .map(AuthorStats::toString).collect(Collectors.joining("; ")));
            out.println("page 0 (size 4): " + page(library, 0, 4));
            out.println("page 1 (size 4): " + page(library, 1, 4));
            out.println("tags per book (pairs grouped in Java; no listagg in Hibernate 5): " + tagsPerBook(library));
            String[] update = bulkUpdate(library);
            out.println("bulk update history +10%: " + update[0] + " rows; loaded 'Sapiens' still says "
                    + update[1] + ", after refresh " + update[2]);
            out.println("bulk delete unused tags: " + deleteUnusedTags(library) + " row");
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
