package com.tutorials.springmvc5.catalog;

import com.tutorials.springmvc5.database.StorageProfiles;
import com.tutorials.springmvc5.database.jdbc.JdbcConfig;
import com.tutorials.springmvc5.database.jpa.JpaConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Root application context: the non-web beans (repository and service).
 *
 * <p>Classic Spring MVC has two contexts: this "root" context, shared by the whole web
 * application, and a child context per DispatcherServlet holding the web beans (see
 * {@code bootstrap.WebConfig}). Web beans can see root beans, not the other way round.
 *
 * <p>Where books are stored depends on the active Spring profile (see {@link StorageProfiles}):
 * the in-memory repository below by default, or the {@code jdbc} / {@code jpa} configurations
 * imported here, each guarded by its own {@code @Profile}, so importing them costs nothing when
 * they are not active.
 *
 * @author Animesh Kumar Dubey
 */
@Configuration
@Import({JdbcConfig.class, JpaConfig.class})
public class CatalogConfig {

    /** The three books every fresh store starts with (ids 1, 2, 3), in memory or in a database. */
    // Arrays.asList: Java 8 has no List.of (that came in Java 9).
    public static final List<Book> SEED = Collections.unmodifiableList(Arrays.asList(
            Book.unsaved("Effective Java", "Joshua Bloch", "978-0-13-468599-1", 2018),
            Book.unsaved("Java Concurrency in Practice", "Brian Goetz", "978-0-321-34960-6", 2006),
            Book.unsaved("Spring in Action", "Craig Walls", "978-1-61729-757-1", 2022)));

    /**
     * The repository, pre-filled with three books so the API has something to show. Only when
     * neither the {@code jdbc} nor the {@code jpa} profile is active, which makes it the default.
     *
     * @return a seeded in-memory repository
     */
    @Bean
    @Profile(StorageProfiles.MEMORY_IS_DEFAULT)
    public InMemoryBookRepository bookRepository() {
        InMemoryBookRepository repository = new InMemoryBookRepository();
        repository.saveAll(SEED);
        return repository;
    }

    /**
     * @param bookRepository injected by type: the in-memory, JDBC or JPA repository
     * @return the catalogue service
     */
    @Bean
    public BookService bookService(BookRepository bookRepository) {
        return new BookService(bookRepository);
    }
}
