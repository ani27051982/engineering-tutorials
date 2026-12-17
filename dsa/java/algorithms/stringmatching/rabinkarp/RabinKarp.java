package algorithms.stringmatching.rabinkarp;

import java.util.ArrayList;
import java.util.List;

/**
 * Rabin-Karp string matching: compare rolling hashes of every text window with the pattern's
 * hash, and verify hits character by character. O(n + m) expected, O(n * m) worst case.
 *
 * @author Animesh Kumar Dubey
 */
public final class RabinKarp {

    /** Hash base: one digit per possible ASCII/byte value. */
    public static final long BASE = 256;

    /** Hash modulus, a prime; {@code MOD * 256 + 255} stays far below 2^63. */
    public static final long MOD = 1_000_000_007L;

    private RabinKarp() {
        // static helpers only
    }

    /**
     * Polynomial hash of a string: {@code h = 0}; for each character
     * {@code h = (h * 256 + code) mod 1_000_000_007}. The same in every language of this repo
     * (characters are ASCII). O(|s|) time.
     *
     * @param s the string
     * @return its hash in {@code [0, MOD)}, 0 for {@code ""}
     */
    public static long rabinKarpHash(String s) {
        long h = 0;
        for (int i = 0; i < s.length(); i++) {
            h = (h * BASE + s.charAt(i)) % MOD;
        }
        return h;
    }

    /**
     * Every start index (ascending) where {@code pattern} occurs in {@code text}, overlapping
     * matches included.
     *
     * <p>Hash the pattern and the first window. Slide the window one step with
     * {@code h = ((h - out * high) mod p * 256 + in) mod p}, where {@code high = 256^(m-1) mod p}
     * is the weight of the character leaving. Java's {@code %} keeps the sign of the dividend,
     * so the subtraction is normalised back into {@code [0, p)} before going on. Equal hashes are
     * only CANDIDATES (different strings can collide), so each one is verified with a direct
     * comparison before it is reported.
     *
     * <p>O(n + m) expected time; O(n * m) worst case when many windows collide or match.
     * O(1) extra space besides the output.
     *
     * @param text    the text to search
     * @param pattern the non-empty pattern
     * @return the match positions; empty if the pattern is longer than the text
     * @throws IllegalArgumentException if {@code pattern} is empty
     */
    public static List<Integer> rabinKarpSearch(String text, String pattern) {
        if (pattern.isEmpty()) {
            throw new IllegalArgumentException("pattern must not be empty");
        }
        int n = text.length();
        int m = pattern.length();
        List<Integer> out = new ArrayList<>();
        if (m > n) {
            return out;
        }
        long high = 1;
        for (int i = 1; i < m; i++) {
            high = high * BASE % MOD;
        }
        long target = rabinKarpHash(pattern);
        long h = rabinKarpHash(text.substring(0, m));
        for (int i = 0; ; i++) {
            if (h == target && text.regionMatches(i, pattern, 0, m)) { // verify: hashes collide
                out.add(i);
            }
            if (i + m == n) {
                break;
            }
            h = ((h - text.charAt(i) * high) % MOD + MOD) % MOD; // drop the leaving character
            h = (h * BASE + text.charAt(i + m)) % MOD;          // add the entering one
        }
        return out;
    }

    /**
     * Demo of Rabin-Karp: a rolling polynomial hash slides over the text in O(1) per step, and
     * characters are compared only when the hashes agree. Shows the hash itself, matches, an
     * edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.stringmatching.rabinkarp.RabinKarp}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Rabin-Karp ==");
        // hash("ab") = 'a' * BASE + 'b' = 97 * 256 + 98, reduced mod MOD.
        System.out.println("rabinKarpHash(\"ab\") -> " + rabinKarpHash("ab") + " (BASE " + BASE + ", MOD " + MOD + ")");
        System.out.println("rabinKarpHash(\"abc\") -> " + rabinKarpHash("abc"));
        System.out.println("rabinKarpSearch(\"abracadabra\", \"abra\") -> " + rabinKarpSearch("abracadabra", "abra"));
        // Equal hashes are double-checked character by character, so a collision cannot give a false match.
        System.out.println("rabinKarpSearch(\"aaaa\", \"aa\") -> " + rabinKarpSearch("aaaa", "aa") + " (overlapping)");
        // Edge case: the empty string hashes to 0.
        System.out.println("rabinKarpHash(\"\") -> " + rabinKarpHash(""));
        try {
            rabinKarpSearch("abc", "");
        } catch (IllegalArgumentException e) {
            System.out.println("rabinKarpSearch(\"abc\", \"\") -> error: " + e.getMessage());
        }
    }
}
