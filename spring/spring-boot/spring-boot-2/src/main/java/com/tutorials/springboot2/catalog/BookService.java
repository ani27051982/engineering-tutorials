package com.tutorials.springboot2.catalog;

import com.tutorials.springboot2.autoconfig.IsbnValidator;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Business logic of the catalogue: ISBN rules, duplicate detection and the entity/DTO mapping.
 *
 * <p>Notes on the Spring idioms used:
 * <ul>
 *   <li>Constructor injection with a single constructor needs no {@code @Autowired} (since Spring 4.3),
 *       makes dependencies explicit and lets unit tests call {@code new BookService(mockRepo, validator)}.</li>
 *   <li>{@code @Transactional(readOnly = true)} on the class makes every method transactional;
 *       write methods override it. Read-only transactions let Hibernate skip dirty checking.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
@Service
@Transactional(readOnly = true)
public class BookService {

    private final BookRepository repository;
    private final IsbnValidator isbnValidator;

    /**
     * @param repository    Spring Data repository (generated at startup)
     * @param isbnValidator provided by our own {@code IsbnAutoConfiguration}
     */
    public BookService(BookRepository repository, IsbnValidator isbnValidator) {
        this.repository = repository;
        this.isbnValidator = isbnValidator;
    }

    /**
     * Lists books sorted by title, optionally only one author's.
     *
     * @param author author filter, {@code null} or blank for all books
     * @return matching books as DTOs
     */
    public List<BookResponse> list(String author) {
        List<Book> books = (author == null || author.trim().isEmpty())
                ? repository.findAllByOrderByTitleAsc()
                : repository.findByAuthorIgnoreCaseOrderByTitleAsc(author.trim());
        return books.stream().map(BookResponse::from).collect(Collectors.toList());
    }

    /**
     * Looks up one book.
     *
     * @param id database id
     * @return the book
     * @throws BookNotFoundException when the id is unknown
     */
    public BookResponse get(long id) {
        return repository.findById(id).map(BookResponse::from).orElseThrow(() -> new BookNotFoundException(id));
    }

    /**
     * Adds a book after checking the ISBN checksum and that the ISBN is not already catalogued.
     * Bean Validation has already checked the shape of the request in the controller.
     *
     * @param request validated request body
     * @return the saved book (with its generated id)
     * @throws InvalidBookException {@code invalid-isbn} or {@code duplicate-isbn}
     */
    @Transactional
    public BookResponse create(BookRequest request) {
        if (!isbnValidator.isValid(request.getIsbn())) {
            throw new InvalidBookException("invalid-isbn", "ISBN " + request.getIsbn() + " has a wrong check digit");
        }
        // Normalise first, so "978-0-13..." and "97801..." are recognised as the same book.
        String isbn = isbnValidator.normalise(request.getIsbn());
        if (repository.findByIsbn(isbn).isPresent()) {
            throw duplicate(isbn);
        }
        try {
            // An IDENTITY id makes Hibernate run the INSERT inside save(), so a violation surfaces here, not at commit.
            Book saved = repository.save(new Book(isbn, request.getTitle().trim(), request.getAuthor().trim(),
                    request.getPublishedYear(), request.getCopies()));
            return BookResponse.from(saved);
        } catch (DataIntegrityViolationException ex) {
            // Another request inserted the same ISBN after our check. The unique constraint is the only
            // one a validated request can still break.
            throw duplicate(isbn);
        }
    }

    private static InvalidBookException duplicate(String isbn) {
        return new InvalidBookException("duplicate-isbn", "ISBN " + isbn + " is already in the catalogue");
    }

    /**
     * Removes a book.
     *
     * @param id database id
     * @throws BookNotFoundException when the id is unknown (so DELETE is not silently "successful")
     */
    @Transactional
    public void delete(long id) {
        // One statement that reports what it did. With existsById() first and deleteById() second, two
        // simultaneous requests both see the row and the slower one fails with a 500.
        if (repository.deleteOneById(id) == 0) {
            throw new BookNotFoundException(id);
        }
    }
}
