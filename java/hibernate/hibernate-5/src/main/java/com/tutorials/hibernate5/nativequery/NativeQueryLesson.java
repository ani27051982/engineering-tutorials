package com.tutorials.hibernate5.nativequery;

import com.tutorials.hibernate5.dto.BookSummary;
import com.tutorials.hibernate5.hql.HqlLesson;
import com.tutorials.hibernate5.model.Book;
import com.tutorials.hibernate5.support.Db;
import com.tutorials.hibernate5.support.Library;
import com.tutorials.hibernate5.support.SampleData;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.util.List;
import java.util.stream.Collectors;
import org.hibernate.query.NativeQuery;

/**
 * Lesson 8: native SQL through Hibernate.
 *
 * <p>Use native queries for what HQL cannot say or says badly: vendor functions and hints,
 * recursive CTEs, window functions and string aggregation (HQL in Hibernate 5 has none of
 * them; 6 added most), or a hand-tuned query a DBA
 * gave you. You give up portability: the SQL names tables and columns, and may only run on one
 * database (see {@link #tagListSql}).
 *
 * <p>Three ways to read the rows:
 * <ul>
 *   <li><b>scalars</b>: {@code Object[]} per row, you cast each column;</li>
 *   <li><b>entities</b>: {@code createNativeQuery(sql, Book.class)} returns managed entities,
 *       provided the SQL selects every mapped column ({@code select *} or {@code b.*});</li>
 *   <li><b>DTOs</b>: a {@code @SqlResultSetMapping} with {@code @ConstructorResult} (declared on
 *       {@link Book}) builds DTOs from named columns.</li>
 * </ul>
 * <b>Pending changes.</b> Hibernate does not parse native SQL, so it does not know which tables the
 * query reads. With the native bootstrap used here it then flushes nothing in {@code FlushMode.AUTO}:
 * the query misses changes that you made in this session and that are not flushed yet. Declare the
 * tables with {@code addSynchronizedEntityClass(Book.class)}, or call {@code flush()} first. In
 * Hibernate 5 a result entity ({@code createNativeQuery(sql, Book.class)}) counts as such a declaration;
 * in 6 and 7 it does not. (Bootstrapped through JPA, Hibernate flushes every pending change before a
 * native query.)
 *
 * <p>{@code session.doWork} / {@code doReturningWork} give you the session's JDBC
 * {@code Connection} for anything else (stored procedures with odd parameters, vendor APIs),
 * inside the same transaction.
 *
 * @author Animesh Kumar Dubey
 */
public final class NativeQueryLesson {

    private NativeQueryLesson() {
    }

    /**
     * Title and price of the history books as raw rows.
     *
     * @param library a seeded library
     * @return "title=price" lines
     */
    public static List<String> scalars(Library library) {
        return library.fromTransaction(session -> rows(session.createNativeQuery(
                        "select title, price from book where genre = :genre order by title")
                .setParameter("genre", "HISTORY")) // the column holds the enum's name
                .stream()
                .map(row -> row[0] + "=" + new BigDecimal(row[1].toString()).setScale(2).toPlainString())
                .collect(Collectors.toList()));
    }

    /**
     * Loads entities with native SQL and checks that they are managed.
     *
     * @param library a seeded library
     * @return "title (managed=true)" lines for books above a price
     */
    public static List<String> entities(Library library) {
        return library.fromTransaction(session -> session.createNativeQuery(
                        "select * from book where price > :price order by title", Book.class)
                .setParameter("price", new BigDecimal("45"))
                .getResultList().stream()
                .map(book -> book.getTitle() + " (managed=" + session.contains(book) + ")")
                .collect(Collectors.toList()));
    }

    /**
     * Native SQL mapped to DTOs through {@code BookSummaryMapping}.
     *
     * @param library a seeded library
     * @return summaries of the books under 15
     */
    public static List<BookSummary> summaries(Library library) {
        return library.fromTransaction(session -> {
            // Hibernate 5's createNativeQuery(sql, mappingName) returns a raw NativeQuery (6 added
            // an overload that takes the result class), hence the unchecked cast.
            @SuppressWarnings("unchecked")
            List<BookSummary> list = session.createNativeQuery(
                            "select b.title as title, a.name as author_name, b.price as price from book b "
                                    + "join author a on a.id = b.author_id where b.price < 15 order by b.price, b.title",
                            "BookSummaryMapping")
                    .getResultList();
            return list;
        });
    }

    /**
     * The same "tags per book" list as lesson 6, as hand-written SQL: every database spells string
     * aggregation differently.
     *
     * @param db the database
     * @return the SQL for that database
     */
    public static String tagListSql(Db db) {
        String aggregate;
        switch (db) {
            case POSTGRESQL:
                aggregate = "string_agg(t.name, ',' order by t.name)";
                break;
            case MYSQL:
                aggregate = "group_concat(t.name order by t.name separator ',')";
                break;
            case SQLSERVER:
                aggregate = "string_agg(t.name, ',') within group (order by t.name)";
                break;
            default: // H2 and Oracle share the SQL standard's spelling
                aggregate = "listagg(t.name, ',') within group (order by t.name)";
                break;
        }
        return "select b.title, " + aggregate + " from book b join book_tag bt on bt.book_id = b.id "
                + "join tag t on t.id = bt.tag_id where b.genre = 'PROGRAMMING' group by b.title order by b.title";
    }

    /**
     * Runs {@link #tagListSql} on the library's database.
     *
     * @param library a seeded library
     * @return "title: tag,tag" lines
     */
    public static List<String> tagsPerBook(Library library) {
        return library.fromTransaction(session -> rows(session.createNativeQuery(tagListSql(library.db())))
                .stream()
                .map(row -> row[0] + ": " + row[1])
                .collect(Collectors.toList()));
    }

    /**
     * Rows of a native query that selects more than one column. In Hibernate 5 a native query
     * without a result class is a raw {@code NativeQuery} whose rows are {@code Object[]}
     * (6 lets you pass {@code Object[].class} and stay type-safe).
     */
    @SuppressWarnings("unchecked")
    private static List<Object[]> rows(NativeQuery<?> query) {
        return (List<Object[]>) query.getResultList();
    }

    /**
     * Uses the session's own JDBC connection.
     *
     * @param library a library
     * @return the database product name from the JDBC metadata
     */
    public static String jdbcProduct(Library library) {
        return library.fromTransaction(session ->
                session.doReturningWork(connection -> connection.getMetaData().getDatabaseProductName()));
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Lesson 8: native SQL ==");
        try (Library library = Library.open("nativequery")) {
            SampleData.seed(library);
            out.println("scalars (Object[]): " + scalars(library));
            out.println("entities (Book.class): " + entities(library));
            out.println("@ConstructorResult -> BookSummary:");
            summaries(library).forEach(summary -> out.println("  " + summary));
            out.println("database-specific SQL on " + library.db().key() + ": " + tagListSql(library.db()));
            List<String> nativeTags = tagsPerBook(library);
            out.println("  -> " + nativeTags);
            out.println("same as the HQL version (lesson 6): " + nativeTags.equals(HqlLesson.tagsPerBook(library)));
            out.println("doReturningWork, JDBC connection of the session: " + jdbcProduct(library));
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
