package com.tutorials.springmvc7.database;

import java.io.PrintStream;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import com.tutorials.springmvc7.catalog.Book;
import com.tutorials.springmvc7.catalog.BookStore;
import com.tutorials.springmvc7.catalog.CatalogConfig;
import com.tutorials.springmvc7.catalog.Genre;

import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * Starts the catalogue's root context with one storage profile and walks the store through the
 * same steps, so the three styles can be compared line by line. Used by the {@code main} methods
 * of {@code JdbcBookRepository} and {@code JpaBookRepository} and by the tests.
 *
 * <p>No web server: {@link AnnotationConfigApplicationContext} is the plain, non-web Spring
 * container, and {@link CatalogConfig} (the root context of the web app) needs nothing else.
 *
 * @author Animesh Kumar Dubey
 */
public final class RepositoryDemo {

    /** The book the demo adds, with a fixed date so the output never changes. */
    private static final Book REFACTORING = new Book(0, "9780134757599", "Refactoring",
            "Improving the Design of Existing Code", "Martin Fowler", 2018, Genre.SOFTWARE, LocalDate.of(2026, 6, 15));

    private RepositoryDemo() {
    }

    /**
     * Creates and starts a context: profile first, then the {@code db} property, then refresh.
     * Both must be set BEFORE {@code refresh()}, because that is when {@code @Profile} is evaluated
     * and the DataSource is built.
     *
     * @param profile  {@code memory}, {@code jdbc} or {@code jpa}
     * @param database which database the jdbc/jpa profiles use
     * @return the running context; close it (try-with-resources) to close the pool
     */
    public static AnnotationConfigApplicationContext start(String profile, Database database) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.getEnvironment().setActiveProfiles(profile);
        // addFirst: this property source wins over -Ddb and the DB variable.
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("demo", Map.of("db", database.key())));
        context.register(CatalogConfig.class);
        context.refresh();
        return context;
    }

    /**
     * The demo: list, insert, find, count, then the error path (a duplicate ISBN saved directly,
     * bypassing the service's check). Deterministic: ids restart at 1 on every start.
     *
     * @param out      where to print
     * @param profile  storage profile
     * @param database database for jdbc/jpa (printed, ignored by memory)
     */
    public static void run(PrintStream out, String profile, Database database) {
        try (AnnotationConfigApplicationContext context = start(profile, database)) {
            BookStore store = context.getBean(BookStore.class);
            String where = switch (profile) {
                case StorageProfiles.JDBC, StorageProfiles.JPA -> database.key();
                default -> "the heap";
            };
            out.println(styleOf(profile) + " on " + where
                    + " (" + AopUtils.getTargetClass(store).getSimpleName() + ")"); // the class behind the proxy
            out.println("seeded books:");
            store.findAll().forEach(book -> out.println("  " + line(book)));

            Book saved = store.save(REFACTORING);
            out.println("save new book -> id " + saved.id());
            out.println("findById " + saved.id() + " -> " + store.findById(saved.id()).map(RepositoryDemo::line).orElse("empty"));
            out.println("findByIsbn 9780134757599 -> " + store.findByIsbn("9780134757599").map(Book::title).orElse("none"));
            out.println("findById 99 -> " + store.findById(99).map(RepositoryDemo::line).orElse("empty"));
            out.println("count -> " + store.count());

            // Error path. BookService normally rejects a taken ISBN; here we go round it.
            try {
                store.save(REFACTORING);
                out.println("duplicate ISBN saved directly -> accepted: a map has no unique constraint");
            } catch (DataIntegrityViolationException e) {
                // JDBC throws its subclass DuplicateKeyException; the common parent is what to catch.
                out.println("duplicate ISBN saved directly -> rejected by the UNIQUE constraint "
                        + "(DataIntegrityViolationException), transaction rolled back");
            }
            out.println("count -> " + store.count());
        }
    }

    private static String styleOf(String profile) {
        return switch (profile) {
            case StorageProfiles.JDBC -> "JdbcTemplate";
            case StorageProfiles.JPA -> "JPA / Hibernate";
            default -> "In-memory map";
        };
    }

    private static String line(Book book) {
        return book.id() + " | " + book.isbn() + " | " + book.title()
                + (book.subtitle() == null ? "" : ": " + book.subtitle())
                + " | " + book.author() + " | " + book.year() + " | " + book.genre() + " | " + book.addedOn();
    }

    /**
     * Runs the demo for all three styles, one after the other, on the database chosen with
     * {@code DB} (H2 when unset).
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        Database database = Database.selected();
        for (String profile : List.of(StorageProfiles.MEMORY, StorageProfiles.JDBC, StorageProfiles.JPA)) {
            run(System.out, profile, database);
            System.out.println();
        }
    }
}
