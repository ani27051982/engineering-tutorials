package com.tutorials.springboot4.catalog;

import java.util.List;

import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Business logic of the catalogue on top of {@link BookRepository}.
 *
 * <p>{@code @Transactional(readOnly = true)} at class level makes every method a read-only
 * transaction (Hibernate skips dirty checking); {@link #add} overrides it with a read-write one.
 *
 * @author Animesh Kumar Dubey
 */
@Service
@Transactional(readOnly = true)
public class BookService {

    /** Length of the author column, which holds all names joined together. */
    static final int MAX_AUTHOR_LENGTH = 255;

    private final BookRepository repository;

    /**
     * @param repository Spring Data repository (constructor injection, no @Autowired needed)
     */
    public BookService(BookRepository repository) {
        this.repository = repository;
    }

    /**
     * @param id catalogue id
     * @return the book
     * @throws BookNotFoundException for an unknown id
     */
    public Book get(long id) {
        return repository.findById(id).orElseThrow(() -> new BookNotFoundException(id));
    }

    /** @return every book ordered by id */
    public List<Book> all() {
        return repository.findAllByOrderById();
    }

    /**
     * @param genre a shelf, or {@code null} for every book
     * @return the books, ordered by id
     */
    public List<Book> byGenre(@Nullable Genre genre) {
        return genre == null ? all() : repository.findByGenreOrderById(genre);
    }

    /** @return number of books */
    public long count() {
        return repository.count();
    }

    /**
     * Adds a book after checking the business rules.
     *
     * @param isbn     13 digits
     * @param title    non-blank
     * @param subtitle optional; blank means none
     * @param author   non-blank
     * @param year     1450 or later
     * @param genre    shelf
     * @return the saved book (with its id)
     */
    @Transactional
    public Book add(String isbn, String title, @Nullable String subtitle, String author, int year, Genre genre) {
        if (!isbn.matches("\\d{13}")) {
            throw new InvalidBookException("isbn must be exactly 13 digits");
        }
        if (title.isBlank() || author.isBlank()) {
            throw new InvalidBookException("title and author must not be blank");
        }
        if (year < 1450) {
            throw new InvalidBookException("year must be 1450 or later");
        }
        if (author.length() > MAX_AUTHOR_LENGTH) {
            throw new InvalidBookException("the authors must not exceed " + MAX_AUTHOR_LENGTH + " characters together");
        }
        if (repository.findByIsbn(isbn).isPresent()) {
            throw duplicate(isbn);
        }
        String cleanSubtitle = (subtitle == null || subtitle.isBlank()) ? null : subtitle.strip();
        try {
            // An IDENTITY id makes Hibernate run the INSERT inside save(), so a violation surfaces here, not at commit.
            return repository.save(new Book(isbn, title.strip(), cleanSubtitle, author.strip(), year, genre));
        } catch (DataIntegrityViolationException ex) {
            // Another request inserted the same ISBN after our check. The unique constraint is the only
            // one a validated request can still break.
            throw duplicate(isbn);
        }
    }

    private static InvalidBookException duplicate(String isbn) {
        return new InvalidBookException("a book with isbn " + isbn + " already exists");
    }
}
