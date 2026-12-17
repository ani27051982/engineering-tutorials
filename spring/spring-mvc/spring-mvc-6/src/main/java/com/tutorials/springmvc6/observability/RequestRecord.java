package com.tutorials.springmvc6.observability;

/**
 * One finished HTTP request as seen by the observation API.
 *
 * @param method  HTTP method
 * @param uri     the matched URI <em>pattern</em> ({@code /api/books/{id}}), not the raw path
 * @param status  response status
 * @param outcome SUCCESS, CLIENT_ERROR, SERVER_ERROR ...
 * @author Animesh Kumar Dubey
 */
public record RequestRecord(String method, String uri, String status, String outcome) {
}
