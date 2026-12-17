package com.tutorials.springmvc7.query;

import java.util.List;

import com.tutorials.springmvc7.versioning.BookV2;

/**
 * Response of the QUERY search.
 *
 * @param count number of books returned
 * @param books the books, version 2.0 shape
 * @author Animesh Kumar Dubey
 */
public record SearchResult(int count, List<BookV2> books) {
}
