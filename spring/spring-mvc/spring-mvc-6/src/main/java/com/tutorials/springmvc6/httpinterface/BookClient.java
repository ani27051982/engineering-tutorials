package com.tutorials.springmvc6.httpinterface;

import com.tutorials.springmvc6.catalog.Book;
import com.tutorials.springmvc6.rest.BookRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.service.annotation.DeleteExchange;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

import java.util.List;

/**
 * Client-only HTTP interface for the annotated {@code /api/books} controller (which keeps its
 * own {@code @RequestMapping}s). This is the common case: describing a remote API you call.
 *
 * <p>Method signatures decide how responses are read: a plain type is the decoded body (errors
 * throw {@code RestClientResponseException}), {@code ResponseEntity} also exposes status and
 * headers, {@code void} ignores the body.
 *
 * @author Animesh Kumar Dubey
 */
@HttpExchange(url = "/api/books", accept = "application/json")
public interface BookClient {

    /**
     * @param author optional author filter
     * @return the books
     */
    @GetExchange
    List<Book> list(@RequestParam(required = false) String author);

    /**
     * @param id the id
     * @return the book (404 throws {@code HttpClientErrorException.NotFound})
     */
    @GetExchange("/{id}")
    Book get(@PathVariable long id);

    /**
     * @param request the new book, sent as JSON
     * @return status 201, Location header and the saved book
     */
    @PostExchange(contentType = "application/json")
    ResponseEntity<Book> create(@RequestBody BookRequest request);

    /**
     * @param id the id to delete
     */
    @DeleteExchange("/{id}")
    void delete(@PathVariable long id);
}
