package com.tutorials.springboot4.catalog;

import java.util.List;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Fills the empty in-memory database with five demo books at startup.
 *
 * <p>{@link ApplicationRunner} beans run once the context is fully started, before the
 * application reports itself ready (readiness probe UP).
 *
 * @author Animesh Kumar Dubey
 */
@Component
public class CatalogSeeder implements ApplicationRunner {

    /** The demo books, in id order. */
    static final List<Book> DEMO_BOOKS = List.of(
            new Book("9780134685991", "Effective Java", null, "Joshua Bloch", 2018, Genre.SOFTWARE),
            new Book("9780132350884", "Clean Code", "A Handbook of Agile Software Craftsmanship",
                    "Robert C. Martin", 2008, Genre.SOFTWARE),
            new Book("9780201633610", "Design Patterns", "Elements of Reusable Object-Oriented Software",
                    "Erich Gamma & Richard Helm & Ralph Johnson & John Vlissides", 1994, Genre.SOFTWARE),
            new Book("9780141439518", "Pride and Prejudice", null, "Jane Austen", 1813, Genre.FICTION),
            new Book("9780060935467", "To Kill a Mockingbird", null, "Harper Lee", 1960, Genre.FICTION));

    private final BookRepository repository;

    /**
     * @param repository where the books go
     */
    public CatalogSeeder(BookRepository repository) {
        this.repository = repository;
    }

    @Override
    public void run(ApplicationArguments args) {
        // Only seed an empty database, so a restart against a persistent DB would not duplicate rows.
        if (repository.count() == 0) {
            // New instances each time: an entity object must not be saved into two contexts.
            DEMO_BOOKS.forEach(b -> repository.save(new Book(b.getIsbn(), b.getTitle(), b.getSubtitle(),
                    b.getAuthor(), b.getPublishedYear(), b.getGenre())));
        }
    }
}
