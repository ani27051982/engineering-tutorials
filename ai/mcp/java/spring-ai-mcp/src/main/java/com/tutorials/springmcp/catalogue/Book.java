package com.tutorials.springmcp.catalogue;

/**
 * One book in the shared example domain of every lesson: the "library catalogue".
 *
 * <p>A record, so it serialises to the same JSON object everywhere ({@code id}, {@code title},
 * {@code author}, {@code year}, {@code available}) and golden files stay stable.
 *
 * @param id        stable catalogue id, {@code B} followed by three digits (for example {@code B001})
 * @param title     book title
 * @param author    author name
 * @param year      year of first publication
 * @param available whether a copy can be reserved right now
 * @author Animesh Kumar Dubey
 */
public record Book(String id, String title, String author, int year, boolean available) {

    /**
     * Returns a copy of this book with a different availability flag.
     *
     * @param nowAvailable the new flag
     * @return a new {@code Book}
     */
    public Book withAvailable(boolean nowAvailable) {
        return new Book(id, title, author, year, nowAvailable);
    }
}
