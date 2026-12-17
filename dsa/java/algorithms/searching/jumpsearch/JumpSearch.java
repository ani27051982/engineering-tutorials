package algorithms.searching.jumpsearch;

import java.util.List;

/**
 * Jump search: on sorted data, jump ahead in blocks of {@code sqrt(n)} until the block that can
 * contain the target is found, then scan that block linearly.
 *
 * <p>O(sqrt(n)) comparisons, O(1) extra space. Slower than binary search in comparisons, but it
 * only ever moves <em>forward</em> (plus one short backward step), which suits storage where
 * jumping back is expensive.
 *
 * @author Animesh Kumar Dubey
 */
public final class JumpSearch {

    private JumpSearch() {
        // static helpers only
    }

    /**
     * Finds the <em>leftmost</em> index of {@code target} in an ascending list. O(sqrt(n)).
     *
     * <p>{@code step = floor(sqrt(n))} (at least 1 for a non-empty list). Blocks are
     * {@code [prev, end)}; we jump while the <em>last element of the current block</em> is
     * smaller than the target, because then the target (and all its duplicates) must lie further
     * right. When we stop, the first occurrence is inside {@code [prev, min(end, n))}: everything
     * before {@code prev} is smaller than the target. The scan returns the first match and stops
     * early at the first larger element.
     *
     * <p>Why {@code < target} and not {@code <= target}: with duplicates straddling a block
     * boundary, jumping on {@code <=} skips past the leftmost copy.
     *
     * @param sorted ascending list (duplicates allowed); elements must be non-null
     * @param target value to find
     * @param <T>    element type
     * @return the first index holding {@code target}, or -1
     */
    public static <T extends Comparable<? super T>> int jumpSearch(List<? extends T> sorted, T target) {
        int n = sorted.size();
        if (n == 0) {
            return -1;
        }
        int step = integerSqrt(n);
        int prev = 0;
        int end = step;
        while (end < n && sorted.get(end - 1).compareTo(target) < 0) {
            prev = end;
            end += step;
        }
        for (int i = prev; i < Math.min(end, n); i++) {
            int cmp = sorted.get(i).compareTo(target);
            if (cmp == 0) {
                return i;
            }
            if (cmp > 0) {
                return -1; // sorted: nothing further right can equal target
            }
        }
        return -1;
    }

    /** {@code floor(sqrt(n))} for {@code n >= 1} in integer arithmetic (no floating-point rounding). */
    private static int integerSqrt(int n) {
        int root = 0;
        while ((long) (root + 1) * (root + 1) <= n) {
            root++;
        }
        return root;
    }
}
