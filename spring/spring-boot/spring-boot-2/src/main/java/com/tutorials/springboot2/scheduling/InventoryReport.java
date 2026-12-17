package com.tutorials.springboot2.scheduling;

import java.time.Instant;

/**
 * Immutable snapshot produced by {@link InventoryReportJob}: how many books and copies existed at a moment.
 *
 * @author Animesh Kumar Dubey
 */
public final class InventoryReport {

    private final long books;
    private final long copies;
    private final Instant createdAt;

    /**
     * @param books     number of titles
     * @param copies    total copies
     * @param createdAt when the snapshot was taken
     */
    public InventoryReport(long books, long copies, Instant createdAt) {
        this.books = books;
        this.copies = copies;
        this.createdAt = createdAt;
    }

    /** @return number of titles */
    public long getBooks() {
        return books;
    }

    /** @return total copies */
    public long getCopies() {
        return copies;
    }

    /** @return when the snapshot was taken */
    public Instant getCreatedAt() {
        return createdAt;
    }
}
