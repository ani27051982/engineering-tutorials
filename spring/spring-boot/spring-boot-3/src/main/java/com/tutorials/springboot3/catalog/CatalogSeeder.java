package com.tutorials.springboot3.catalog;

import java.util.List;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.stereotype.Component;

/**
 * Inserts the four sample books on startup when {@code catalog.seed=true}.
 *
 * <p>{@code @ConditionalOnBooleanProperty} is new in Boot 3.5: a shorter, type-safe form of
 * {@code @ConditionalOnProperty(name = "...", havingValue = "true")}.
 *
 * @author Animesh Kumar Dubey
 */
@Component
@ConditionalOnBooleanProperty("catalog.seed")
public class CatalogSeeder implements ApplicationRunner {

    /** Real books with valid ISBN-13s (hyphenated on purpose). */
    static final List<BookRequest> SAMPLES = List.of(
            new BookRequest("978-0-13-468599-1", "Effective Java", "Joshua Bloch", 2018, 3),
            new BookRequest("978-0-321-34960-6", "Java Concurrency in Practice", "Brian Goetz", 2006, 2),
            new BookRequest("978-1-61729-545-4", "Spring Boot in Action", "Craig Walls", 2015, 1),
            new BookRequest("978-0-13-235088-4", "Clean Code", "Robert C. Martin", 2008, 4));

    private final BookRepository repository;
    private final BookService service;

    /**
     * @param repository to check for existing data
     * @param service    to insert with the normal validation
     */
    public CatalogSeeder(BookRepository repository, BookService service) {
        this.repository = repository;
        this.service = service;
    }

    /**
     * {@link ApplicationRunner} is the parsed-arguments sibling of {@code CommandLineRunner}.
     *
     * @param args parsed command-line arguments (unused)
     */
    @Override
    public void run(ApplicationArguments args) {
        if (repository.count() == 0) {
            SAMPLES.forEach(service::create);
        }
    }
}
