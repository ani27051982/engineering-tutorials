package com.tutorials.hibernate6.support;

/**
 * A snapshot of {@link CountingDataSource}'s counters: what really went to the JDBC driver.
 *
 * @author Animesh Kumar Dubey
 */
public final class JdbcCounts {

    private final int executions;
    private final int batches;
    private final int batchedRows;

    private JdbcCounts(int executions, int batches, int batchedRows) {
        this.executions = executions;
        this.batches = batches;
        this.batchedRows = batchedRows;
    }

    /**
     * Reads the counters of a library.
     *
     * @param library the library
     * @return the current counts
     */
    public static JdbcCounts of(Library library) {
        CountingDataSource jdbc = library.jdbc();
        return new JdbcCounts(jdbc.executions(), jdbc.batches(), jdbc.batchedRows());
    }

    /** @return statements executed one at a time (including sequence calls and selects) */
    public int executions() {
        return executions;
    }

    /** @return executeBatch() calls */
    public int batches() {
        return batches;
    }

    /** @return rows sent inside batches */
    public int batchedRows() {
        return batchedRows;
    }

    @Override
    public String toString() {
        return executions + " statement(s) on their own, " + batches + " batch(es) with " + batchedRows + " rows";
    }
}
