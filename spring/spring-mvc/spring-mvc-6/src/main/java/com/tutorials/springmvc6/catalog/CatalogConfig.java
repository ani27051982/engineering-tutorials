package com.tutorials.springmvc6.catalog;

import com.tutorials.springmvc6.database.StorageProfiles;
import com.tutorials.springmvc6.database.jdbc.JdbcConfig;
import com.tutorials.springmvc6.database.jpa.JpaConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;

import java.util.List;

/**
 * Root application context: repository and service (shared by all web components).
 *
 * <p>The repository depends on the active Spring profile (see {@link StorageProfiles}): the
 * in-memory one below by default, or the {@code jdbc} / {@code jpa} configurations imported
 * here, each guarded by its own {@code @Profile}.
 *
 * @author Animesh Kumar Dubey
 */
@Configuration(proxyBeanMethods = false) // no CGLIB subclass needed: no @Bean calls another @Bean
@Import({JdbcConfig.class, JpaConfig.class})
public class CatalogConfig {

    /** The three books every fresh context starts with. */
    public static final List<Book> SEED = List.of(
            Book.unsaved("Effective Java", "Joshua Bloch", "978-0-13-468599-1", 2018),
            Book.unsaved("Java Concurrency in Practice", "Brian Goetz", "978-0-321-34960-6", 2006),
            Book.unsaved("Spring in Action", "Craig Walls", "978-1-61729-757-1", 2022));

    /**
     * Only when neither the {@code jdbc} nor the {@code jpa} profile is active: the default.
     *
     * @return a repository pre-filled with {@link #SEED} (ids 1, 2, 3)
     */
    @Bean
    @Profile(StorageProfiles.MEMORY_IS_DEFAULT)
    public BookRepository bookRepository() {
        BookRepository repository = new BookRepository();
        SEED.forEach(repository::save);
        return repository;
    }

    /**
     * @param bookRepository the store of the active profile (in memory, JDBC or JPA)
     * @return the catalogue service
     */
    @Bean
    public BookService bookService(BookStore bookRepository) {
        return new BookService(bookRepository);
    }
}
