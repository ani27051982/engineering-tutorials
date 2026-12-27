package com.tutorials.hibernate7.hql;

import com.tutorials.hibernate7.dto.AuthorStats;
import com.tutorials.hibernate7.dto.BookSummary;
import com.tutorials.hibernate7.model.Book;
import com.tutorials.hibernate7.model.Genre;
import com.tutorials.hibernate7.support.Library;
import com.tutorials.hibernate7.support.SampleData;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Lesson 6: HQL, Hibernate's object query language (a superset of JPQL).
 *
 * <p>HQL talks about entities and their fields ({@code Book}, {@code b.author.name}), never
 * tables and columns, and Hibernate translates it into the dialect's SQL. Hibernate 6 rewrote the
 * whole query engine on a "semantic query model" (SQM): HQL and Criteria share one tree, many
 * SQL functions became portable ({@code listagg}, {@code extract}, {@code format}, window
 * functions, set operations), and results are read by position instead of column aliases.
 *
 * <ul>
 *   <li><b>Parameters</b>: always bind values ({@code :genre} or {@code ?1}), never concatenate
 *       them: binding prevents SQL injection and lets the database reuse the plan.</li>
 *   <li><b>Projections</b>: {@code select new BookSummary(...)} fills a record directly; no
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
 * Since Hibernate 6, {@code createSelectionQuery} is separate from {@code createMutationQuery}, so a
 * query's kind is checked when it is created.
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
        return library.fromTransaction(session -> session.createSelectionQuery(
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
        return library.fromTransaction(session -> session.createSelectionQuery(
                        "select b.title from Book b where b.price < ?1 order by b.price, b.title", String.class)
                .setParameter(1, maxPrice)
                .getResultList());
    }

    /**
     * Projects every programming book into a record (an implicit join through {@code b.author}).
     *
     * @param library a seeded library
     * @return summaries, most expensive first
     */
    public static List<BookSummary> programmingSummaries(Library library) {
        return library.fromTransaction(session -> session.createSelectionQuery(
                "select new com.tutorials.hibernate7.dto.BookSummary(b.title, b.author.name, b.price) "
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
        return library.fromTransaction(session -> session.createSelectionQuery(
                        "select b.title || ' (' || a.name || ')' from Book b join b.author a "
                                + "left join b.publisher p where p is null order by b.title", String.class)
                .getResultList());
    }

    /**
     * Count and average per author, only authors with more than one book.
     *
     * @param library a seeded library
     * @return one record per author
     */
    public static List<AuthorStats> prolificAuthors(Library library) {
        return library.fromTransaction(session -> session.createSelectionQuery(
                "select new com.tutorials.hibernate7.dto.AuthorStats(a.name, count(b), avg(b.price)) "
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
        return library.fromTransaction(session -> session.createSelectionQuery(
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
            Book sapiens = session.createSelectionQuery("from Book where isbn = 'B08'", Book.class).getSingleResult();
            int rows = session.createMutationQuery("update Book b set b.price = b.price * :factor where b.genre = :genre")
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
            List<Long> unused = session.createSelectionQuery(
                    "select t.id from Tag t where t.books is empty", Long.class).getResultList();
            return unused.isEmpty() ? 0 : session.createMutationQuery("delete from Tag t where t.id in :ids")
                    .setParameter("ids", unused)
                    .executeUpdate();
        });
    }

    /**
     * Tag names per book with HQL's portable {@code listagg}: Hibernate (6 and 7) renders it as
     * LISTAGG, string_agg, GROUP_CONCAT or STRING_AGG depending on the database.
     *
     * @param library a seeded library
     * @return "title: tag,tag" lines for the programming books
     */
    public static List<String> tagsPerBook(Library library) {
        return library.fromTransaction(session -> session.createSelectionQuery(
                        "select b.title || ': ' || listagg(t.name, ',') within group (order by t.name) "
                                + "from Book b join b.tags t where b.genre = :genre group by b.title order by b.title",
                        String.class)
                .setParameter("genre", Genre.PROGRAMMING)
                .getResultList());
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
            out.println("listagg (portable since Hibernate 6): " + tagsPerBook(library));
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
