package com.tutorials.springboot3.catalog;

import com.tutorials.springboot3.observability.CatalogObservations;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Catalogue business logic: ISBN rules, duplicate detection and observed lookups.
 *
 * @author Animesh Kumar Dubey
 */
@Service
@Transactional(readOnly = true)
public class BookService {

    private final BookRepository repository;
    private final CatalogObservations observations;

    /**
     * @param repository   Spring Data repository
     * @param observations wraps lookups in Micrometer observations
     */
    public BookService(BookRepository repository, CatalogObservations observations) {
        this.repository = repository;
        this.observations = observations;
    }

    /**
     * @param author optional author filter ({@code null}/blank for all)
     * @return books sorted by title
     */
    public List<BookResponse> list(String author) {
        // String.isBlank() (Java 11) and Stream.toList() (Java 16) are available now that Boot needs Java 17+.
        List<Book> books = (author == null || author.isBlank())
                ? repository.findAllByOrderByTitleAsc()
                : repository.findByAuthorIgnoreCaseOrderByTitleAsc(author.strip());
        return books.stream().map(BookResponse::from).toList();
    }

    /**
     * Observed lookup of one book.
     *
     * @param id book id
     * @return the book
     * @throws BookNotFoundException rendered as a 404 problem document
     */
    public BookResponse get(long id) {
        return observations.lookup(id, () -> repository.findById(id).map(BookResponse::from))
                .orElseThrow(() -> new BookNotFoundException(id));
    }

    /**
     * Validates the ISBN rules and saves a new book.
     *
     * @param request validated request
     * @return the saved book
     * @throws InvalidBookException 400 for a wrong check digit, 409 for a duplicate
     */
    @Transactional
    public BookResponse create(BookRequest request) {
        if (!Isbn.isValid13(request.isbn())) {
            throw InvalidBookException.invalidIsbn(request.isbn());
        }
        String isbn = Isbn.normalise(request.isbn());
        if (repository.findByIsbn(isbn).isPresent()) {
            throw InvalidBookException.duplicate(isbn);
        }
        Book saved = repository.save(new Book(isbn, request.title().strip(), request.author().strip(),
                request.publishedYear(), request.copies()));
        return BookResponse.from(saved);
    }

    /**
     * @param id book id
     * @throws BookNotFoundException when unknown
     */
    @Transactional
    public void delete(long id) {
        if (!repository.existsById(id)) {
            throw new BookNotFoundException(id);
        }
        repository.deleteById(id);
    }
}
