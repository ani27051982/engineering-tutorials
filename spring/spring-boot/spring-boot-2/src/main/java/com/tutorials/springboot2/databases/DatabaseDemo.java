package com.tutorials.springboot2.databases;

import com.tutorials.springboot2.SpringBoot2TutorialApplication;
import com.tutorials.springboot2.catalog.Book;
import com.tutorials.springboot2.catalog.BookRepository;
import java.io.PrintStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import javax.persistence.EntityManagerFactory;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;

/**
 * Writes and reads the same {@code books} table twice, once with Spring Data JPA (Hibernate) and
 * once with {@link org.springframework.jdbc.core.JdbcTemplate}, then exits. Run it against H2 or
 * any of the four real databases:
 *
 * <pre>
 * make demo-db                 # H2 in memory, nothing to start
 * make demo-db DB=postgresql   # or mysql, oracle, sqlserver (docker compose -f databases/docker-compose.yml up -d)
 * </pre>
 *
 * <p>The class is a {@link CommandLineRunner} but deliberately not a {@code @Component}: only
 * {@link #main} registers it (as a second source of the {@link SpringApplication}), so the normal
 * application and the tests never run it by accident. Every line it prints is the same on every
 * database except the first two, which name the database and the Hibernate dialect Boot detected.
 *
 * @author Animesh Kumar Dubey
 */
public class DatabaseDemo implements CommandLineRunner {

    /** ISBNs owned by the demo; it removes only these rows, so it never touches other data. */
    static final String REFACTORING = "9780134757599";
    static final String DDD = "9780321125217";

    private final BookRepository jpa;
    private final BookJdbcRepository jdbc;
    private final EntityManagerFactory entityManagerFactory;

    /**
     * @param jpa                  the Spring Data JPA repository (Hibernate)
     * @param jdbc                 the JdbcTemplate repository
     * @param entityManagerFactory used only to ask Hibernate which dialect it picked
     */
    public DatabaseDemo(BookRepository jpa, BookJdbcRepository jdbc, EntityManagerFactory entityManagerFactory) {
        this.jpa = jpa;
        this.jdbc = jdbc;
        this.entityManagerFactory = entityManagerFactory;
    }

    /**
     * Starts the application without a web server, with the database profile named by the first
     * argument or the {@code DB} environment variable (none means H2), runs the demo and exits.
     *
     * @param args optional first argument: postgresql, mysql, oracle or sqlserver
     */
    public static void main(String[] args) {
        String db = args.length > 0 ? args[0] : System.getenv().getOrDefault("DB", "");
        SpringApplication app = new SpringApplication(SpringBoot2TutorialApplication.class, DatabaseDemo.class);
        app.setWebApplicationType(WebApplicationType.NONE); // no Tomcat: this is a batch-style run
        Map<String, Object> quiet = new HashMap<>();
        quiet.put("spring.main.banner-mode", "off");
        quiet.put("logging.level.root", "warn");
        // The demo provokes a duplicate key on purpose; Hibernate would log it as an ERROR.
        quiet.put("logging.level.org.hibernate.engine.jdbc.spi.SqlExceptionHelper", "off");
        app.setDefaultProperties(quiet);
        if (!db.trim().isEmpty()) {
            app.setAdditionalProfiles(db.trim());
        }
        // exit() closes the context (and with it the connection pool) before the JVM stops.
        System.exit(SpringApplication.exit(app.run()));
    }

    /**
     * Called by Spring Boot once the context is ready.
     *
     * @param args the application arguments (unused)
     */
    @Override
    public void run(String... args) {
        demo(System.out);
    }

    /**
     * The demo itself: every step prints one line. Re-runnable: it first deletes its own two rows.
     *
     * @param out where the lines go
     */
    public void demo(PrintStream out) {
        out.println("database: " + jdbc.databaseProductName());
        out.println("hibernate dialect: " + dialect());
        jdbc.deleteByIsbn(REFACTORING);
        jdbc.deleteByIsbn(DDD);

        // 1. JPA: an object in, an INSERT out. The identity column fills in the id.
        Book refactoring = jpa.save(new Book(REFACTORING, "Refactoring", "Martin Fowler", 2018, 2));
        out.println("jpa:  saved \"" + refactoring.getTitle() + "\", id generated: " + (refactoring.getId() != null));

        // 2. JdbcTemplate: we write the INSERT and ask for the generated key ourselves.
        long dddId = jdbc.insert(DDD, "Domain-Driven Design", "Eric Evans", 2003, 1);
        out.println("jdbc: inserted \"Domain-Driven Design\", id generated: " + (dddId > 0));

        // 3. Each style reads what the other one wrote: one table, one schema.
        out.println("jdbc: reads " + jdbc.findByIsbn(REFACTORING).map(BookRow::toString).orElse("nothing"));
        out.println("jpa:  reads " + jpa.findByIsbn(DDD).map(b -> b.getTitle() + " by " + b.getAuthor()).orElse("nothing"));

        // 4. An UPDATE through JDBC is visible to the next JPA read (a new transaction, a fresh entity).
        jdbc.updateCopies(REFACTORING, 5);
        out.println("jdbc: copies of Refactoring set to 5, jpa reads " + jpa.findByIsbn(REFACTORING).get().getCopies());
        out.println("both: total copies agree: " + (jpa.totalCopies() == jdbc.totalCopies()));

        // 5. Error path: the unique constraint on isbn, translated by Spring into the same exception
        //    type whatever the database's own error code (23505, 1062, ORA-00001, 2627...).
        try {
            jdbc.insert(DDD, "Duplicate", "Nobody", 2000, 1);
        } catch (DuplicateKeyException e) {
            out.println("jdbc: duplicate isbn -> " + e.getClass().getSimpleName());
        }
        try {
            jpa.saveAndFlush(new Book(REFACTORING, "Duplicate", "Nobody", 2000, 1));
        } catch (DataIntegrityViolationException e) {
            out.println("jpa:  duplicate isbn -> DataIntegrityViolationException");
        }
        out.println("left for you to inspect: " + titles(List.of(jdbc.findByIsbn(DDD).get(), jdbc.findByIsbn(REFACTORING).get())));
    }

    /** @return the simple class name of the Hibernate dialect Boot let Hibernate auto-detect */
    private String dialect() {
        return entityManagerFactory.unwrap(SessionFactoryImplementor.class).getJdbcServices().getDialect()
                .getClass().getSimpleName();
    }

    /** @return the rows' titles in order, e.g. [A, B] */
    private static String titles(List<BookRow> rows) {
        return rows.stream().map(BookRow::getTitle).collect(Collectors.toList()).toString();
    }
}
