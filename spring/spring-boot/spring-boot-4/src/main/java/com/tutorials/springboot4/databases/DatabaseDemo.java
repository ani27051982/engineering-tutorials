package com.tutorials.springboot4.databases;

import java.io.PrintStream;
import java.util.Map;

import com.tutorials.springboot4.SpringBoot4TutorialApplication;
import com.tutorials.springboot4.catalog.Book;
import com.tutorials.springboot4.catalog.BookRepository;
import com.tutorials.springboot4.catalog.Genre;

import jakarta.persistence.EntityManagerFactory;

import org.hibernate.engine.spi.SessionFactoryImplementor;

import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;

/**
 * Writes and reads the same {@code books} table with Spring Data JPA (Hibernate 7), with
 * {@code JdbcClient} and, for comparison, with {@code JdbcTemplate}, then exits. Run it against H2
 * or any of the four real databases:
 *
 * <pre>
 * make demo-db                 # H2 in memory, nothing to start
 * make demo-db DB=postgresql   # or mysql, oracle, sqlserver (docker compose -f databases/docker-compose.yml up -d)
 * </pre>
 *
 * <p>The class is a {@link CommandLineRunner} but deliberately not a {@code @Component}: only
 * {@link #main} registers it (as a second source of the {@link SpringApplication}), so the web
 * application and the tests never run it by accident. Every line it prints is the same on every
 * database except the first two, which name the database and the Hibernate dialect.
 *
 * @author Animesh Kumar Dubey
 */
public class DatabaseDemo implements CommandLineRunner {

    /** ISBNs owned by the demo; it removes only these rows, never other data. */
    static final String REFACTORING = "9780134757599";
    static final String DDD = "9780321125217";

    private final BookRepository jpa;
    private final BookJdbcClientRepository jdbcClient;
    private final BookJdbcTemplateRepository jdbcTemplate;
    private final EntityManagerFactory entityManagerFactory;

    /**
     * @param jpa                  the Spring Data JPA repository
     * @param jdbcClient           the JdbcClient repository
     * @param jdbcTemplate         the JdbcTemplate repository
     * @param entityManagerFactory used only to ask Hibernate which dialect it picked
     */
    public DatabaseDemo(BookRepository jpa, BookJdbcClientRepository jdbcClient,
                        BookJdbcTemplateRepository jdbcTemplate, EntityManagerFactory entityManagerFactory) {
        this.jpa = jpa;
        this.jdbcClient = jdbcClient;
        this.jdbcTemplate = jdbcTemplate;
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
        SpringApplication app = new SpringApplication(SpringBoot4TutorialApplication.class, DatabaseDemo.class);
        app.setWebApplicationType(WebApplicationType.NONE); // a batch-style run: no Tomcat
        app.setDefaultProperties(Map.of(
                "spring.main.banner-mode", "off",
                "logging.level.root", "warn",
                // The demo provokes a duplicate key on purpose; Hibernate would log it as an ERROR.
                "logging.level.org.hibernate.orm.jdbc.error", "off"));
        if (!db.isBlank()) {
            app.setAdditionalProfiles(db.strip());
        }
        // exit() closes the context (and with it the connection pool) before the JVM stops.
        System.exit(SpringApplication.exit(app.run()));
    }

    /**
     * Called by Spring Boot once the context is ready (after the CatalogSeeder runner).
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
        out.println("database: " + jdbcTemplate.databaseProductName());
        out.println("hibernate dialect: " + dialect());
        jdbcClient.deleteByIsbn(REFACTORING);
        jdbcClient.deleteByIsbn(DDD);

        // 1. JPA: save an object, Hibernate writes the INSERT and reads back the identity value.
        Book refactoring = jpa.save(new Book(REFACTORING, "Refactoring", "Improving the Design of Existing Code",
                "Martin Fowler", 2018, Genre.SOFTWARE));
        out.println("jpa:      saved \"" + refactoring.getTitle() + "\", id generated: " + (refactoring.getId() != null));

        // 2. JdbcClient: our INSERT, named parameters, a NULL subtitle, the enum stored by name.
        long dddId = jdbcClient.insert(DDD, "Domain-Driven Design", null, "Eric Evans", 2003, Genre.SOFTWARE);
        out.println("jdbc:     inserted \"Domain-Driven Design\", id generated: " + (dddId > 0));

        // 3. JdbcClient maps the record by column name; JdbcTemplate needs our RowMapper. Same row.
        BookRow viaClient = jdbcClient.findByIsbn(REFACTORING).orElseThrow();
        BookRow viaTemplate = jdbcTemplate.findByIsbn(REFACTORING).orElseThrow();
        out.println("jdbc:     reads " + viaClient.title() + " (" + viaClient.genre() + "), JdbcTemplate reads the same row: "
                + viaClient.equals(viaTemplate));
        out.println("jpa:      reads " + jpa.findByIsbn(DDD).map(b -> b.getTitle() + ", subtitle " + b.getSubtitle()).orElse("nothing"));

        // 4. An UPDATE through JDBC is visible to the next JPA read (new transaction, fresh entity).
        jdbcClient.updateSubtitle(DDD, "Tackling Complexity in the Heart of Software");
        out.println("jdbc:     subtitle set, jpa reads " + jpa.findByIsbn(DDD).orElseThrow().getSubtitle());
        out.println("all three count the same rows: " + (jpa.count() == jdbcClient.count() && jpa.count() == jdbcTemplate.count()));

        // 5. Error path: the unique constraint on isbn. Spring turns each database's own error
        //    code (23505, 1062, ORA-00001, 2627...) into the same exception type.
        try {
            jdbcClient.insert(DDD, "Duplicate", null, "Nobody", 2000, Genre.HISTORY);
        } catch (DuplicateKeyException e) {
            out.println("jdbc:     duplicate isbn -> " + e.getClass().getSimpleName());
        }
        try {
            jpa.saveAndFlush(new Book(REFACTORING, "Duplicate", null, "Nobody", 2000, Genre.HISTORY));
        } catch (DataIntegrityViolationException e) {
            out.println("jpa:      duplicate isbn -> DataIntegrityViolationException");
        }
        out.println("left for you to inspect: " + jdbcClient.findByIsbn(DDD).orElseThrow().title() + ", "
                + jdbcClient.findByIsbn(REFACTORING).orElseThrow().title());
    }

    /** @return the simple class name of the Hibernate dialect, detected from the JDBC metadata */
    private String dialect() {
        return entityManagerFactory.unwrap(SessionFactoryImplementor.class).getJdbcServices().getDialect()
                .getClass().getSimpleName();
    }
}
