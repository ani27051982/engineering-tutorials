package com.tutorials.indexing.table;

import java.util.SplittableRandom;

/**
 * Deterministic order rows: the same seed always gives the same table.
 *
 * @author Animesh Kumar Dubey
 */
public final class RowGenerator {

    /** createdAt of the first order (2026-01-01T00:00:00Z). */
    public static final long EPOCH = 1_767_225_600L;

    /** Seconds between two consecutive orders on average. */
    public static final long SECONDS_PER_ORDER = 10;

    private final SplittableRandom rng;
    private final int users;

    /**
     * Creates a generator.
     *
     * @param seed  random seed
     * @param users number of distinct users
     */
    public RowGenerator(long seed, int users) {
        this.rng = new SplittableRandom(seed);
        this.users = users;
    }

    /**
     * The columns of the order that will get this id.
     *
     * @param id the id it will get (orders are created in id order)
     * @return the eight column values
     */
    public long[] next(long id) {
        long[] c = new long[Schema.COLUMNS.size()];
        c[0] = 1 + rng.nextInt(users);
        int s = rng.nextInt(100);
        c[1] = s < 70 ? 0 : s < 90 ? 1 : s < 98 ? 2 : 3;
        c[2] = EPOCH + id * SECONDS_PER_ORDER + rng.nextInt((int) SECONDS_PER_ORDER);
        c[3] = 100 + rng.nextInt(99_901);
        c[4] = rng.nextInt(50);
        c[5] = 1 + rng.nextInt(5_000);
        c[6] = 1 + rng.nextInt(500);
        c[7] = rng.nextInt(100) < 95 ? 0 : 1 + rng.nextInt(100);
        return c;
    }
}
