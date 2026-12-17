package algorithms.twopointers.validpalindrome;

/**
 * Valid palindrome: pointers move inward from both ends, skipping characters that do not count.
 * O(n) time, O(1) space.
 *
 * @author Animesh Kumar Dubey
 */
public final class ValidPalindrome {

    private ValidPalindrome() {
        // static helpers only
    }

    /**
     * Whether {@code text} reads the same forwards and backwards, considering only ASCII
     * letters and digits and ignoring case. O(n) time, O(1) space.
     *
     * @param text any string
     * @return {@code true} for a palindrome (the empty string is one)
     */
    public static boolean isPalindrome(String text) {
        int i = 0;
        int j = text.length() - 1;
        while (i < j) {
            if (!isAsciiAlphanumeric(text.charAt(i))) {
                i++;
            } else if (!isAsciiAlphanumeric(text.charAt(j))) {
                j--;
            } else {
                if (Character.toLowerCase(text.charAt(i)) != Character.toLowerCase(text.charAt(j))) {
                    return false;
                }
                i++;
                j--;
            }
        }
        return true;
    }

    // Character.isLetterOrDigit would also accept non-ASCII letters such as 'é'.
    private static boolean isAsciiAlphanumeric(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    /**
     * Demo of the two-pointer palindrome check: skip anything that is not an ASCII letter or
     * digit, compare case-insensitively from both ends. Shows a sentence, a near miss, an edge
     * case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.twopointers.validpalindrome.ValidPalindrome}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Valid palindrome ==");
        System.out.println("isPalindrome(\"A man, a plan, a canal: Panama\") -> " + isPalindrome("A man, a plan, a canal: Panama"));
        System.out.println("isPalindrome(\"race a car\") -> " + isPalindrome("race a car"));
        // Digits count: "0P" compares '0' with 'p', which differ.
        System.out.println("isPalindrome(\"0P\") -> " + isPalindrome("0P"));
        // Edge cases: empty, or nothing but punctuation, reads the same both ways.
        System.out.println("isPalindrome(\"\") -> " + isPalindrome("") + ", isPalindrome(\".,!\") -> " + isPalindrome(".,!"));
        try {
            isPalindrome(null);
        } catch (NullPointerException e) {
            System.out.println("isPalindrome(null) -> error: NullPointerException (a string is required)");
        }
    }
}
