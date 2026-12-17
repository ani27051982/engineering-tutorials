package com.tutorials.springmvc5.catalog;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Arrays;

/**
 * Root application context: the non-web beans (repository and service).
 *
 * <p>Classic Spring MVC has two contexts: this "root" context, shared by the whole web
 * application, and a child context per DispatcherServlet holding the web beans (see
 * {@code bootstrap.WebConfig}). Web beans can see root beans, not the other way round.
 *
 * @author Animesh Kumar Dubey
 */
@Configuration
public class CatalogConfig {

    /**
     * The repository, pre-filled with three books so the API has something to show.
     *
     * @return a seeded in-memory repository
     */
    @Bean
    public InMemoryBookRepository bookRepository() {
        InMemoryBookRepository repository = new InMemoryBookRepository();
        // Arrays.asList: Java 8 has no List.of (that came in Java 9).
        repository.saveAll(Arrays.asList(
                Book.unsaved("Effective Java", "Joshua Bloch", "978-0-13-468599-1", 2018),
                Book.unsaved("Java Concurrency in Practice", "Brian Goetz", "978-0-321-34960-6", 2006),
                Book.unsaved("Spring in Action", "Craig Walls", "978-1-61729-757-1", 2022)));
        return repository;
    }

    /**
     * @param bookRepository injected by type from the method above
     * @return the catalogue service
     */
    @Bean
    public BookService bookService(BookRepository bookRepository) {
        return new BookService(bookRepository);
    }
}
