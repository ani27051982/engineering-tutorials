package com.tutorials.springmvc6.restclient;

import com.tutorials.springmvc6.catalog.Book;
import com.tutorials.springmvc6.rest.BookRequest;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Optional;

/**
 * A hand-written client for the catalogue using {@link RestClient} (Spring 6.1).
 *
 * <p>RestClient is the synchronous successor of {@code RestTemplate} with the fluent API of the
 * reactive {@code WebClient}: {@code get().uri(...).retrieve().body(...)}. It shares
 * RestTemplate's infrastructure (message converters, request factories, interceptors) but needs
 * no reactive dependencies. (Spring 7.1 deprecates RestTemplate in its favour.)
 *
 * <p>Three ways to read a response are shown: {@code retrieve().body()} for the happy path,
 * {@code exchange()} for full control over status and body, and a custom error path that decodes
 * the server's {@link ProblemDetail}.
 *
 * @author Animesh Kumar Dubey
 */
public class BookRestClient {

    /** List of books: generic types need a ParameterizedTypeReference (type erasure). */
    private static final ParameterizedTypeReference<List<Book>> BOOK_LIST = new ParameterizedTypeReference<>() { };

    private final RestClient rest;

    /**
     * @param baseUrl scheme, host and port of the catalogue
     */
    public BookRestClient(String baseUrl) {
        this.rest = RestClient.builder()
                .baseUrl(baseUrl)
                .defaultHeader("Accept", MediaType.APPLICATION_JSON_VALUE) // sent with every request
                .build();
    }

    /**
     * Happy path: 4xx/5xx would throw {@code RestClientResponseException}.
     *
     * @param author optional author filter
     * @return the books
     */
    public List<Book> list(String author) {
        return rest.get()
                .uri(uri -> uri.path("/api/books").queryParamIfPresent("author", Optional.ofNullable(author)).build())
                .retrieve()
                .body(BOOK_LIST);
    }

    /**
     * {@code exchange()} hands over the raw response, so "404" can be a normal result.
     *
     * @param id the book id
     * @return the book, or empty when the server answers 404
     */
    public Optional<Book> find(long id) {
        return rest.get()
                .uri("/api/books/{id}", id)          // URI template, variables are encoded for us
                .exchange((request, response) -> response.getStatusCode().isSameCodeAs(HttpStatus.NOT_FOUND)
                        ? Optional.<Book>empty()
                        : Optional.ofNullable(response.bodyTo(Book.class)));
    }

    /**
     * Creates a book; any error response is decoded as a problem detail and thrown.
     *
     * @param request the new book
     * @return the saved book
     * @throws CatalogProblemException with the server's problem when the request fails
     */
    public Book create(BookRequest request) {
        return rest.post()
                .uri("/api/books")
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)                        // serialised by the Jackson converter
                .exchange((req, response) -> {
                    if (response.getStatusCode().isError()) {
                        // Spring's Jackson setup knows how to read ProblemDetail (including extra properties).
                        throw new CatalogProblemException(response.bodyTo(ProblemDetail.class));
                    }
                    return response.bodyTo(Book.class);
                });
    }
}
