package com.tutorials.springmvc7.httpservice;

import com.tutorials.springmvc7.query.BookQuery;
import com.tutorials.springmvc7.query.SearchResult;

import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.service.annotation.HttpExchange;

/**
 * Declarative client for the search endpoint, in the "catalog" group next to
 * {@link CatalogClient} (both share that group's RestClient and its configuration).
 *
 * <p>The 7.1 HTTP {@code QUERY} method has no shortcut annotation such as {@code @QueryExchange}
 * yet, so the general {@code @HttpExchange(method = "QUERY")} is used. The body is sent exactly
 * as for a POST.
 *
 * @author Animesh Kumar Dubey
 */
public interface SearchClient {

    /**
     * @param query the search criteria, sent as the request body
     * @return the matching books
     */
    @HttpExchange(method = "QUERY", url = "/api/search", contentType = "application/json",
            accept = "application/json")
    SearchResult search(@RequestBody BookQuery query);
}
