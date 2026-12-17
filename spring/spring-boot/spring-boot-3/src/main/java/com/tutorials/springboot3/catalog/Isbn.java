package com.tutorials.springboot3.catalog;

/**
 * ISBN-13 helpers (normalisation and check digit). Pure functions, so a {@code final} utility class.
 *
 * <p>The Boot 2 module wrapped this logic in its own auto-configuration; here the focus is on what
 * Boot 3 added, so the rules are a plain helper.
 *
 * @author Animesh Kumar Dubey
 */
public final class Isbn {

    private Isbn() {
    }

    /**
     * Removes spaces and hyphens.
     *
     * @param raw ISBN as typed
     * @return digits only (or {@code null} for {@code null})
     */
    public static String normalise(String raw) {
        return raw == null ? null : raw.replace("-", "").replace(" ", "");
    }

    /**
     * Checks shape and check digit of an ISBN-13 (weights 1,3,1,3...; total divisible by 10).
     *
     * @param raw ISBN as typed
     * @return whether it is a valid ISBN-13
     */
    public static boolean isValid13(String raw) {
        String isbn = normalise(raw);
        if (isbn == null || !isbn.matches("\\d{13}")) {
            return false;
        }
        int sum = 0;
        for (int i = 0; i < 13; i++) {
            int digit = isbn.charAt(i) - '0';
            sum += (i % 2 == 0) ? digit : digit * 3;
        }
        return sum % 10 == 0;
    }
}
