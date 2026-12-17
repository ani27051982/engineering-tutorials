package com.tutorials.springboot2.startup;

import com.tutorials.springboot2.catalog.BookRepository;
import com.tutorials.springboot2.catalog.BookRequest;
import com.tutorials.springboot2.catalog.BookService;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Inserts sample books once the application has started.
 *
 * <p>A {@link CommandLineRunner} runs after the context is refreshed and before
 * {@code SpringApplication.run} returns, so every bean (including the repository and transactions)
 * is ready. Typical uses: seeding data, warming caches, one-off maintenance tasks.
 * {@code @Order} decides the order when there are several runners.
 *
 * <p>The seeder only exists when {@code catalog.seed=true}, so tests that need an empty
 * database simply leave the property off.
 *
 * @author Animesh Kumar Dubey
 */
@Component
@Order(1)
@ConditionalOnProperty(prefix = "catalog", name = "seed", havingValue = "true")
public class CatalogSeeder implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(CatalogSeeder.class);

    /** Real books with valid ISBN-13s; hyphenated on purpose to exercise normalisation. */
    static final List<BookRequest> SAMPLE_BOOKS = List.of(
            new BookRequest("978-0-13-468599-1", "Effective Java", "Joshua Bloch", 2018, 3),
            new BookRequest("978-0-321-34960-6", "Java Concurrency in Practice", "Brian Goetz", 2006, 2),
            new BookRequest("978-1-61729-545-4", "Spring Boot in Action", "Craig Walls", 2015, 1),
            new BookRequest("978-0-13-235088-4", "Clean Code", "Robert C. Martin", 2008, 4));

    private final BookRepository repository;
    private final BookService service;

    /**
     * @param repository used to check whether the table is empty
     * @param service    used to insert, so the same validation applies as for API calls
     */
    public CatalogSeeder(BookRepository repository, BookService service) {
        this.repository = repository;
        this.service = service;
    }

    /**
     * Seeds only an empty catalogue, so restarting against a persistent database is harmless.
     *
     * @param args the application's command-line arguments (unused)
     */
    @Override
    public void run(String... args) {
        if (repository.count() > 0) {
            log.info("Catalogue already has data, skipping seed");
            return;
        }
        SAMPLE_BOOKS.forEach(service::create);
        log.info("Seeded {} sample books", SAMPLE_BOOKS.size());
    }
}
