package com.tutorials.springmvc5.database;

import com.tutorials.springmvc5.catalog.Book;
import com.tutorials.springmvc5.catalog.BookRepository;
import com.tutorials.springmvc5.catalog.CatalogConfig;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.dao.DataIntegrityViolationException;

import java.io.PrintStream;
import java.util.Collections;
import java.util.Optional;

/**
 * Starts the catalogue's root context with one storage profile and walks a repository through
 * the same steps, so the three styles can be compared line by line. Used by the {@code main}
 * methods of {@code JdbcBookRepository} and {@code JpaBookRepository} and by the tests.
 *
 * <p>No web server: {@link AnnotationConfigApplicationContext} is the plain, non-web Spring
 * container, and {@link CatalogConfig} (the root context of the web app) needs nothing else.
 *
 * @author Animesh Kumar Dubey
 */
public final class RepositoryDemo {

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
        context.getEnvironment().getPropertySources().addFirst(
                new MapPropertySource("demo", Collections.<String, Object>singletonMap("db", database.key())));
        context.register(CatalogConfig.class);
        context.refresh();
        return context;
    }

    /**
     * The demo: list, insert, find, update, delete, then the error path (a duplicate ISBN saved
     * directly, bypassing the service's check). Deterministic: ids restart at 1 on every start.
     *
     * @param out      where to print
     * @param profile  storage profile
     * @param database database for jdbc/jpa (printed, ignored by memory)
     */
    public static void run(PrintStream out, String profile, Database database) {
        try (AnnotationConfigApplicationContext context = start(profile, database)) {
            BookRepository repository = context.getBean(BookRepository.class);
            out.println(styleOf(profile) + " on " + (StorageProfiles.JDBC.equals(profile)
                    || StorageProfiles.JPA.equals(profile) ? database.key() : "the heap")
                    + " (" + AopUtils.getTargetClass(repository).getSimpleName() + ")"); // the class behind the proxy
            out.println("seeded books:");
            repository.findAll().forEach(book -> out.println("  " + line(book)));

            Book saved = repository.save(Book.unsaved("Design Patterns", "Erich Gamma", "978-0-201-63361-0", 1994));
            out.println("save new book -> id " + saved.getId());
            out.println("findByIsbn 978-0-201-63361-0 -> "
                    + repository.findByIsbn("978-0-201-63361-0").map(Book::getTitle).orElse("none"));
            repository.save(new Book(saved.getId(), saved.getTitle(), saved.getAuthor(), saved.getIsbn(), 1995));
            out.println("update year to 1995 -> " + repository.findById(saved.getId()).map(RepositoryDemo::line).orElse("none"));
            out.println("deleteById " + saved.getId() + " -> " + repository.deleteById(saved.getId()));
            out.println("deleteById " + saved.getId() + " again -> " + repository.deleteById(saved.getId()));
            Optional<Book> gone = repository.findById(saved.getId());
            out.println("findById " + saved.getId() + " -> " + (gone.isPresent() ? line(gone.get()) : "empty"));

            // Error path. BookService normally rejects a taken ISBN; here we go round it.
            try {
                repository.save(Book.unsaved("Copy", "Somebody", "978-0-13-468599-1", 2020));
                out.println("duplicate ISBN saved directly -> accepted: a map has no unique constraint");
            } catch (DataIntegrityViolationException e) {
                // JDBC throws its subclass DuplicateKeyException; the common parent is what to catch.
                out.println("duplicate ISBN saved directly -> rejected by the UNIQUE constraint "
                        + "(DataIntegrityViolationException), transaction rolled back");
            }
            out.println("books now: " + repository.findAll().size());
        }
    }

    private static String styleOf(String profile) {
        if (StorageProfiles.JDBC.equals(profile)) {
            return "JdbcTemplate";
        }
        if (StorageProfiles.JPA.equals(profile)) {
            return "JPA / Hibernate";
        }
        return "In-memory map";
    }

    private static String line(Book book) {
        return book.getId() + " | " + book.getTitle() + " | " + book.getAuthor() + " | "
                + book.getIsbn() + " | " + book.getYear();
    }

    /**
     * Runs the demo for all three styles, one after the other, on the database chosen with
     * {@code DB} (H2 when unset).
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        Database database = Database.selected();
        for (String profile : new String[] {StorageProfiles.MEMORY, StorageProfiles.JDBC, StorageProfiles.JPA}) {
            run(System.out, profile, database);
            System.out.println();
        }
    }
}
