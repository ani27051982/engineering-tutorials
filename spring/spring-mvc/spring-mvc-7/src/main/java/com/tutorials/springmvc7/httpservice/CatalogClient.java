package com.tutorials.springmvc7.httpservice;

import java.util.List;

import com.tutorials.springmvc7.versioning.BookV1;
import com.tutorials.springmvc7.versioning.BookV2;
import com.tutorials.springmvc7.versioning.NewBookRequest;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.annotation.HttpExchange;
import org.springframework.web.service.annotation.PostExchange;

/**
 * Declarative HTTP client for the catalogue API: an interface, Spring generates the
 * implementation.
 *
 * <p>Spring 6 introduced {@code @HttpExchange} interfaces; Spring 7 adds two things used here:
 * <ul>
 *   <li>{@code version = "..."} on an exchange: the client sends that API version, written into
 *       the request by the group's {@code ApiVersionInserter} (the {@code API-Version} header, see
 *       {@link HttpServicesConfig}).</li>
 *   <li>The interface is registered as a bean by {@code @ImportHttpServices}; no hand-written
 *       {@code HttpServiceProxyFactory} plumbing per interface any more.</li>
 * </ul>
 * Search (HTTP {@code QUERY}) lives under another path and has its own interface in the same
 * group, {@link SearchClient}: a group may hold any number of interfaces sharing one client.
 *
 * @author Animesh Kumar Dubey
 */
@HttpExchange(url = "/api/books", accept = "application/json")
public interface CatalogClient {

    /**
     * @return all books, version 2.0 shape
     */
    @GetExchange(version = "2.0")
    List<BookV2> list();

    /**
     * @param id catalogue id
     * @return the book in the 2.0 shape
     */
    @GetExchange(url = "/{id}", version = "2.0")
    BookV2 get(@PathVariable long id);

    /**
     * The deprecated version, returned as a {@link ResponseEntity} so callers can read the
     * {@code Deprecation} and {@code Sunset} headers.
     *
     * @param id catalogue id
     * @return status, headers and the 1.0 body
     */
    @GetExchange(url = "/{id}", version = "1.0")
    ResponseEntity<BookV1> getLegacy(@PathVariable long id);

    /**
     * @param request the new book
     * @return the stored book
     */
    @PostExchange(version = "2.0", contentType = "application/json")
    BookV2 create(@RequestBody NewBookRequest request);
}
