package com.tutorials.ridesharing.dispatch;

import java.util.Arrays;

/**
 * Minimum-cost assignment (the Hungarian algorithm, Kuhn-Munkres with potentials).
 *
 * <p>Given a cost for every (rider, driver) pair, find the matching that pairs every rider
 * with a different driver and minimises the total cost. Greedy matching (each rider in turn
 * takes its cheapest free driver) can be far from optimal: the first rider may take the only
 * driver the second rider could reach, while a slightly farther driver was free for the
 * first. This is the O(n^2 m) shortest-augmenting-path version for n rows and m columns,
 * n at most m (the caller transposes otherwise); a dispatch batch of 100 riders and 400
 * candidate drivers takes a few milliseconds.
 *
 * @author Animesh Kumar Dubey
 */
public final class Hungarian {

    private Hungarian() {
    }

    /**
     * Solves an n x m problem with n &lt;= m.
     *
     * @param cost cost[i][j] of giving column j to row i, each at most about 1e12
     * @return for each row, its column
     */
    public static int[] solve(long[][] cost) {
        int n = cost.length;
        if (n == 0) {
            return new int[0];
        }
        int m = cost[0].length;
        if (n > m) {
            throw new IllegalArgumentException("need rows <= columns; transpose the problem");
        }
        final long inf = Long.MAX_VALUE / 4;
        long[] u = new long[n + 1];
        long[] v = new long[m + 1];
        int[] p = new int[m + 1];   // p[j]: row matched to column j (1-based, 0 = none)
        int[] way = new int[m + 1];
        long[] minv = new long[m + 1];
        boolean[] used = new boolean[m + 1];
        for (int i = 1; i <= n; i++) {
            p[0] = i;
            int j0 = 0;
            Arrays.fill(minv, inf);
            Arrays.fill(used, false);
            do {
                used[j0] = true;
                int i0 = p[j0];
                long delta = inf;
                int j1 = 0;
                for (int j = 1; j <= m; j++) {
                    if (!used[j]) {
                        long cur = cost[i0 - 1][j - 1] - u[i0] - v[j];
                        if (cur < minv[j]) {
                            minv[j] = cur;
                            way[j] = j0;
                        }
                        if (minv[j] < delta) {
                            delta = minv[j];
                            j1 = j;
                        }
                    }
                }
                for (int j = 0; j <= m; j++) {
                    if (used[j]) {
                        u[p[j]] += delta;
                        v[j] -= delta;
                    } else {
                        minv[j] -= delta;
                    }
                }
                j0 = j1;
            } while (p[j0] != 0);
            do {
                int j1 = way[j0];
                p[j0] = p[j1];
                j0 = j1;
            } while (j0 != 0);
        }
        int[] rowToCol = new int[n];
        for (int j = 1; j <= m; j++) {
            if (p[j] != 0) {
                rowToCol[p[j] - 1] = j - 1;
            }
        }
        return rowToCol;
    }
}
