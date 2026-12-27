package com.tutorials.hibernate7.criteria;

import com.tutorials.hibernate7.dto.AuthorStats;
import com.tutorials.hibernate7.dto.BookSummary;
import com.tutorials.hibernate7.model.Author;
import com.tutorials.hibernate7.model.Author_;
import com.tutorials.hibernate7.model.Book;
import com.tutorials.hibernate7.model.Book_;
import com.tutorials.hibernate7.model.Genre;
import com.tutorials.hibernate7.model.Publisher;
import com.tutorials.hibernate7.support.Library;
import com.tutorials.hibernate7.support.SampleData;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.CriteriaUpdate;
import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.hibernate.query.Order;
import org.hibernate.query.restriction.Restriction;
import org.hibernate.query.specification.SelectionSpecification;

/**
 * Lesson 7: the JPA Criteria API, the queries of lesson 6 built as Java objects.
 *
 * <p>Criteria shines when the query's shape depends on input (a search form with optional
 * filters, see {@link #search}): you add predicates in code instead of gluing strings. With the
 * <b>static metamodel</b> ({@code Book_.title}, {@code Book_.author}), generated at compile time
 * by {@code hibernate-processor}, a renamed field breaks the build instead of failing at run
 * time. For fixed queries HQL is shorter and easier to read.
 *
 * <p>Since Hibernate 6, Criteria and HQL run through the same engine (SQM), so they produce the same
 * SQL. Hibernate's own legacy {@code session.createCriteria(Book.class)} API (deprecated since
 * 5.2) was removed in 6.0.
 *
 * <p><b>New in Hibernate 7 (incubating):</b> {@link SelectionSpecification} with
 * {@link Restriction} and {@link Order} builds the same kind of dynamic query in a few lines, from
 * the metamodel: {@code SelectionSpecification.create(Book.class).restrict(Restriction.equal(
 * Book_.genre, genre)).sort(Order.asc(Book_.title))}. See {@link #searchWithRestrictions}.
 * "Incubating" means the API may still change in a minor release.
 *
 * @author Animesh Kumar Dubey
 */
public final class CriteriaLesson {

    private CriteriaLesson() {
    }

    /**
     * Titles of one genre.
     *
     * @param library a seeded library
     * @param genre the genre
     * @return titles in alphabetical order
     */
    public static List<String> titlesByGenre(Library library, Genre genre) {
        return library.fromTransaction(session -> {
            CriteriaBuilder cb = session.getCriteriaBuilder();
            CriteriaQuery<String> query = cb.createQuery(String.class);
            Root<Book> book = query.from(Book.class);
            query.select(book.get(Book_.title))
                    .where(cb.equal(book.get(Book_.genre), genre))
                    .orderBy(cb.asc(book.get(Book_.title)));
            return session.createQuery(query).getResultList();
        });
    }

    /**
     * Programming books as records, through {@code cb.construct}.
     *
     * @param library a seeded library
     * @return summaries, most expensive first
     */
    public static List<BookSummary> programmingSummaries(Library library) {
        return library.fromTransaction(session -> {
            CriteriaBuilder cb = session.getCriteriaBuilder();
            CriteriaQuery<BookSummary> query = cb.createQuery(BookSummary.class);
            Root<Book> book = query.from(Book.class);
            Join<Book, Author> author = book.join(Book_.author);
            query.select(cb.construct(BookSummary.class, book.get(Book_.title), author.get(Author_.name),
                            book.get(Book_.price)))
                    .where(cb.equal(book.get(Book_.genre), Genre.PROGRAMMING))
                    .orderBy(cb.desc(book.get(Book_.price)), cb.asc(book.get(Book_.title)));
            return session.createQuery(query).getResultList();
        });
    }

    /**
     * Books without a publisher: a left join and {@code isNull}.
     *
     * @param library a seeded library
     * @return titles
     */
    public static List<String> selfPublished(Library library) {
        return library.fromTransaction(session -> {
            CriteriaBuilder cb = session.getCriteriaBuilder();
            CriteriaQuery<String> query = cb.createQuery(String.class);
            Root<Book> book = query.from(Book.class);
            Join<Book, Publisher> publisher = book.join(Book_.publisher, JoinType.LEFT);
            query.select(book.get(Book_.title)).where(cb.isNull(publisher)).orderBy(cb.asc(book.get(Book_.title)));
            return session.createQuery(query).getResultList();
        });
    }

    /**
     * Count and average per author, more than one book.
     *
     * @param library a seeded library
     * @return one record per author
     */
    public static List<AuthorStats> prolificAuthors(Library library) {
        return library.fromTransaction(session -> {
            CriteriaBuilder cb = session.getCriteriaBuilder();
            CriteriaQuery<AuthorStats> query = cb.createQuery(AuthorStats.class);
            Root<Author> author = query.from(Author.class);
            Join<Author, Book> book = author.join(Author_.books);
            query.select(cb.construct(AuthorStats.class, author.get(Author_.name), cb.count(book),
                            cb.avg(book.get(Book_.price))))
                    .groupBy(author.get(Author_.name))
                    .having(cb.gt(cb.count(book), 1))
                    .orderBy(cb.asc(author.get(Author_.name)));
            return session.createQuery(query).getResultList();
        });
    }

    /**
     * A search with optional filters: only the filters given become predicates.
     *
     * @param library a seeded library
     * @param genre genre or null
     * @param maxPrice inclusive maximum price or null
     * @param titleContains case-insensitive title fragment (plain text, no wildcards) or null
     * @return matching titles
     */
    public static List<String> search(Library library, Genre genre, BigDecimal maxPrice, String titleContains) {
        return library.fromTransaction(session -> {
            CriteriaBuilder cb = session.getCriteriaBuilder();
            CriteriaQuery<String> query = cb.createQuery(String.class);
            Root<Book> book = query.from(Book.class);
            List<Predicate> filters = new ArrayList<>();
            if (genre != null) {
                filters.add(cb.equal(book.get(Book_.genre), genre));
            }
            if (maxPrice != null) {
                filters.add(cb.le(book.get(Book_.price), maxPrice));
            }
            if (titleContains != null && !titleContains.isEmpty()) {
                // locate() takes the fragment as plain text; in a LIKE pattern a % or _ typed by the
                // user would be a wildcard (and [ too on SQL Server) unless you escape it.
                filters.add(cb.gt(cb.locate(cb.lower(book.get(Book_.title)),
                        titleContains.toLowerCase(java.util.Locale.ROOT)), 0));
            }
            query.select(book.get(Book_.title)).where(filters.toArray(new Predicate[0]))
                    .orderBy(cb.asc(book.get(Book_.title)));
            return session.createQuery(query).getResultList();
        });
    }

    /**
     * The same search as {@link #search}, with Hibernate 7's incubating Restriction API: each
     * filter is a value, so there is no CriteriaBuilder, Root or predicate list to manage.
     *
     * @param library a seeded library
     * @param genre genre or null
     * @param maxPrice inclusive maximum price or null
     * @param titleContains case-insensitive title fragment or null
     * @return matching titles
     */
    public static List<String> searchWithRestrictions(Library library, Genre genre, BigDecimal maxPrice,
                                                      String titleContains) {
        SelectionSpecification<Book> specification = SelectionSpecification.create(Book.class)
                .sort(Order.asc(Book_.title));
        if (genre != null) {
            specification.restrict(Restriction.equal(Book_.genre, genre));
        }
        if (maxPrice != null) {
            specification.restrict(Restriction.lessThanOrEqual(Book_.price, maxPrice));
        }
        if (titleContains != null) {
            specification.restrict(Restriction.contains(Book_.title, titleContains, false)); // false: ignore case
        }
        return library.fromTransaction(session -> specification.createQuery(session).getResultList().stream()
                .map(Book::getTitle).collect(Collectors.toList()));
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
        return library.fromTransaction(session -> {
            CriteriaBuilder cb = session.getCriteriaBuilder();
            CriteriaQuery<String> query = cb.createQuery(String.class);
            Root<Book> book = query.from(Book.class);
            query.select(book.get(Book_.title))
                    .orderBy(cb.asc(book.get(Book_.title)), cb.asc(book.get(Book_.id))); // id: a unique tie-breaker
            return session.createQuery(query).setFirstResult(page * size).setMaxResults(size).getResultList();
        });
    }

    /**
     * A bulk update built with {@link CriteriaUpdate}: 5.00 off every fiction book.
     *
     * @param library a seeded library
     * @return rows updated
     */
    public static int discountFiction(Library library) {
        return library.fromTransaction(session -> {
            CriteriaBuilder cb = session.getCriteriaBuilder();
            CriteriaUpdate<Book> update = cb.createCriteriaUpdate(Book.class);
            Root<Book> book = update.from(Book.class);
            update.set(book.get(Book_.price), cb.diff(book.get(Book_.price), new BigDecimal("5.00")))
                    .where(cb.equal(book.get(Book_.genre), Genre.FICTION));
            return session.createMutationQuery(update).executeUpdate();
        });
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Lesson 7: Criteria API with the JPA static metamodel ==");
        try (Library library = Library.open("criteria")) {
            SampleData.seed(library);
            out.println("genre = HISTORY: " + titlesByGenre(library, Genre.HISTORY));
            out.println("cb.construct(BookSummary...):");
            programmingSummaries(library).forEach(summary -> out.println("  " + summary));
            out.println("left join, publisher is null: " + selfPublished(library));
            out.println("group by / having: " + prolificAuthors(library).stream().map(AuthorStats::toString)
                    .collect(Collectors.joining("; ")));
            out.println("page 1 (size 4): " + page(library, 1, 4));
            out.println("search(genre=PROGRAMMING): " + search(library, Genre.PROGRAMMING, null, null));
            out.println("search(maxPrice=40, title~'java'): " + search(library, null, new BigDecimal("40"), "java"));
            out.println("search(no filters): " + search(library, null, null, null).size() + " books");
            out.println("Hibernate 7 Restriction API, maxPrice=40, title~'java': "
                    + searchWithRestrictions(library, null, new BigDecimal("40"), "java"));
            out.println("CriteriaUpdate fiction -5.00: " + discountFiction(library) + " rows");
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
