package com.tutorials.springboot3.jdbcclient;

/**
 * One row of the per-author report.
 *
 * @param author author name
 * @param titles number of titles
 * @param copies total copies
 * @author Animesh Kumar Dubey
 */
public record AuthorStats(String author, long titles, long copies) {
}
