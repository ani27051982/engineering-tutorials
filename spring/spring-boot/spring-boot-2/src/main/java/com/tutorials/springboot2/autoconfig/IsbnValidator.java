package com.tutorials.springboot2.autoconfig;

import java.util.Locale;

/**
 * Normalises and checks ISBN-10 / ISBN-13 numbers.
 *
 * <p>This class is the "library" half of the auto-configuration example: it is plain Java with no
 * Spring annotations, exactly like a class you would ship in a reusable jar. {@link IsbnAutoConfiguration}
 * is the "Spring Boot" half that registers it as a bean when an application puts the jar on its classpath.
 *
 * @author Animesh Kumar Dubey
 */
public class IsbnValidator {

    /** When false, only the length/characters are checked, not the check digit (useful for test data). */
    private final boolean verifyChecksum;

    /**
     * @param verifyChecksum whether the last digit must match the ISBN checksum
     */
    public IsbnValidator(boolean verifyChecksum) {
        this.verifyChecksum = verifyChecksum;
    }

    /** @return whether the check digit is verified */
    public boolean isVerifyChecksum() {
        return verifyChecksum;
    }

    /**
     * Removes spaces and hyphens and upper-cases a trailing {@code x}, so "0-306-40615-2" and
     * "0306406152" are the same book. Returns the input unchanged when it is {@code null}.
     *
     * @param raw ISBN as typed by a user
     * @return the normalised form
     */
    public String normalise(String raw) {
        if (raw == null) {
            return null;
        }
        return raw.replace("-", "").replace(" ", "").toUpperCase(Locale.ROOT);
    }

    /**
     * Checks an ISBN after normalising it.
     *
     * @param raw ISBN as typed by a user (may be {@code null})
     * @return {@code true} for a well-formed ISBN-10 or ISBN-13 (with a correct check digit when enabled)
     */
    public boolean isValid(String raw) {
        String isbn = normalise(raw);
        if (isbn == null) {
            return false;
        }
        if (isbn.length() == 10 && isbn.matches("\\d{9}[\\dX]")) {
            return !verifyChecksum || isbn10ChecksumOk(isbn);
        }
        if (isbn.length() == 13 && isbn.matches("\\d{13}")) {
            return !verifyChecksum || isbn13ChecksumOk(isbn);
        }
        return false;
    }

    /** ISBN-10: sum of digit * weight (10 down to 1) must be divisible by 11; X stands for 10. */
    private static boolean isbn10ChecksumOk(String isbn) {
        int sum = 0;
        for (int i = 0; i < 10; i++) {
            char c = isbn.charAt(i);
            int digit = c == 'X' ? 10 : c - '0';
            sum += digit * (10 - i);
        }
        return sum % 11 == 0;
    }

    /** ISBN-13: digits weighted 1,3,1,3...; the total must be divisible by 10. */
    private static boolean isbn13ChecksumOk(String isbn) {
        int sum = 0;
        for (int i = 0; i < 13; i++) {
            int digit = isbn.charAt(i) - '0';
            sum += (i % 2 == 0) ? digit : digit * 3;
        }
        return sum % 10 == 0;
    }
}
