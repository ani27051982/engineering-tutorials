package com.tutorials.springmvc7.catalog;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;

import com.tutorials.springmvc7.database.StorageProfiles;
import com.tutorials.springmvc7.database.jdbc.JdbcConfig;
import com.tutorials.springmvc7.database.jpa.JpaConfig;
import com.tutorials.springmvc7.registrar.ExportersRegistrar;
import com.tutorials.springmvc7.resilience.ResilienceConfig;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;
import org.springframework.context.annotation.PropertySource;
import org.springframework.core.env.Environment;

/**
 * Root application context: everything that is not web specific.
 *
 * <p>The root context is shared by every DispatcherServlet; controllers live in the child
 * context created from {@code WebConfig}. This split is the classic non-Boot layout and is
 * unchanged in Spring 7.
 *
 * <ul>
 *   <li>{@code @PropertySource} loads {@code catalog.properties} into the {@link Environment}.
 *       It is processed before {@code @Import}, so the imported {@link ExportersRegistrar} can
 *       already read those properties.</li>
 *   <li>{@code @Import(ExportersRegistrar.class)} is the ONLY way a {@code BeanRegistrar} runs
 *       in the annotation model (declaring it as a {@code @Bean} or {@code @Component} would
 *       not call its {@code register} method).</li>
 *   <li>{@link ResilienceConfig} switches on {@code @Retryable} / {@code @ConcurrencyLimit}.</li>
 *   <li>{@link JdbcConfig} and {@link JpaConfig} replace the in-memory store with a database
 *       when their profile is active (see {@link StorageProfiles}); otherwise they add nothing.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
@Configuration(proxyBeanMethods = false)
@PropertySource("classpath:catalog.properties")
@Import({ResilienceConfig.class, ExportersRegistrar.class, JdbcConfig.class, JpaConfig.class})
public class CatalogConfig {

    /**
     * The clock used to stamp new books. When the property {@code catalog.today} is set
     * (e.g. {@code -Dcatalog.today=2026-01-15}) the clock is frozen on that day, which makes
     * responses reproducible in tests; otherwise it is the real UTC clock.
     *
     * @param env the environment (system properties, then catalog.properties)
     * @return the clock
     */
    @Bean
    public Clock catalogClock(Environment env) {
        String today = env.getProperty("catalog.today", "");
        if (today.isBlank()) {
            return Clock.systemUTC();
        }
        return Clock.fixed(LocalDate.parse(today).atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC);
    }

    /**
     * The store, pre-filled with a handful of books so the API has something to show. Only when
     * neither the {@code jdbc} nor the {@code jpa} profile is active, which makes it the default.
     *
     * @return the seeded repository
     */
    @Bean
    @Profile(StorageProfiles.MEMORY_IS_DEFAULT)
    public BookRepository bookRepository() {
        BookRepository repository = new BookRepository();
        seed(repository);
        return repository;
    }

    /**
     * @param repository the store of the active profile (in memory, JDBC or JPA)
     * @param catalogClock the clock for new books
     * @return the service
     */
    @Bean
    public BookService bookService(BookStore repository, Clock catalogClock) {
        return new BookService(repository, catalogClock);
    }

    /**
     * Adds the demo books with fixed dates (so ids 1..5 and their JSON never change).
     *
     * @param repository the store to fill (any {@link BookStore}: the database ones are seeded too)
     */
    public static void seed(BookStore repository) {
        repository.save(new Book(0, "9780134685991", "Effective Java", null, "Joshua Bloch", 2018,
                Genre.SOFTWARE, LocalDate.of(2024, 1, 10)));
        repository.save(new Book(0, "9780132350884", "Clean Code", "A Handbook of Agile Software Craftsmanship",
                "Robert C. Martin", 2008, Genre.SOFTWARE, LocalDate.of(2024, 2, 5)));
        repository.save(new Book(0, "9780201633610", "Design Patterns", "Elements of Reusable Object-Oriented Software",
                "Erich Gamma & Richard Helm & Ralph Johnson & John Vlissides", 1994, Genre.SOFTWARE,
                LocalDate.of(2024, 3, 1)));
        repository.save(new Book(0, "9780141439518", "Pride and Prejudice", null, "Jane Austen", 1813,
                Genre.FICTION, LocalDate.of(2024, 4, 20)));
        repository.save(new Book(0, "9780060935467", "To Kill a Mockingbird", null, "Harper Lee", 1960,
                Genre.FICTION, LocalDate.of(2024, 5, 2)));
    }
}
