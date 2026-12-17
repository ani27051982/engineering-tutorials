package com.tutorials.springmvc6.catalog;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * Root application context: repository and service (shared by all web components).
 *
 * @author Animesh Kumar Dubey
 */
@Configuration(proxyBeanMethods = false) // no CGLIB subclass needed: no @Bean calls another @Bean
public class CatalogConfig {

    /** The three books every fresh context starts with. */
    public static final List<Book> SEED = List.of(
            Book.unsaved("Effective Java", "Joshua Bloch", "978-0-13-468599-1", 2018),
            Book.unsaved("Java Concurrency in Practice", "Brian Goetz", "978-0-321-34960-6", 2006),
            Book.unsaved("Spring in Action", "Craig Walls", "978-1-61729-757-1", 2022));

    /**
     * @return a repository pre-filled with {@link #SEED} (ids 1, 2, 3)
     */
    @Bean
    public BookRepository bookRepository() {
        BookRepository repository = new BookRepository();
        SEED.forEach(repository::save);
        return repository;
    }

    /**
     * @param bookRepository the repository bean
     * @return the catalogue service
     */
    @Bean
    public BookService bookService(BookRepository bookRepository) {
        return new BookService(bookRepository);
    }
}
