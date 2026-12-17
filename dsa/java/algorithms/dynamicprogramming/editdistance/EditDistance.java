package algorithms.dynamicprogramming.editdistance;

/**
 * Edit (Levenshtein) distance: the fewest single-character inserts, deletes and substitutions
 * that turn one string into another. O(|a| * |b|) time, O(|b|) space with two rows.
 *
 * @author Animesh Kumar Dubey
 */
public final class EditDistance {

    private EditDistance() {
        // static helpers only
    }

    /**
     * Levenshtein distance between {@code a} and {@code b}; every operation costs 1 and
     * characters compare case-sensitively ({@code "A"} vs {@code "a"} is 1).
     *
     * <p>{@code d[i][j]} = distance between the first {@code i} characters of {@code a} and the
     * first {@code j} of {@code b}. Base cases: {@code d[0][j] = j} (insert j characters) and
     * {@code d[i][0] = i} (delete i characters). Otherwise
     * {@code d[i][j] = d[i-1][j-1]} when the last characters match, else
     * {@code 1 + min(d[i-1][j] (delete), d[i][j-1] (insert), d[i-1][j-1] (substitute))}.
     * Row {@code i} reads only row {@code i - 1}, so two rows of length {@code |b| + 1} suffice.
     * O(|a| * |b|) time, O(|b|) space.
     *
     * @param a the source string
     * @param b the target string
     * @return the edit distance, {@code >= 0}
     */
    public static int editDistance(String a, String b) {
        int m = b.length();
        int[] previous = new int[m + 1];
        int[] current = new int[m + 1];
        for (int j = 0; j <= m; j++) {
            previous[j] = j; // "" -> b[0..j): j inserts
        }
        for (int i = 1; i <= a.length(); i++) {
            current[0] = i; // a[0..i) -> "": i deletes
            for (int j = 1; j <= m; j++) {
                if (a.charAt(i - 1) == b.charAt(j - 1)) {
                    current[j] = previous[j - 1];
                } else {
                    current[j] = 1 + Math.min(previous[j - 1], Math.min(previous[j], current[j - 1]));
                }
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[m];
    }
}
