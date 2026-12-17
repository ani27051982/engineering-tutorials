package com.tutorials.springmvc6.validation;

import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

/**
 * Checks the ISBN-13 checksum behind {@link ValidIsbn}.
 *
 * <p>ISBN-13 rule: multiply the 13 digits alternately by 1 and 3; the sum must be a multiple of
 * 10. Hyphens and spaces are ignored so users can type ISBNs the way they are printed.
 *
 * @author Animesh Kumar Dubey
 */
public class IsbnValidator implements ConstraintValidator<ValidIsbn, String> {

    /**
     * Pure function so it can be unit-tested and reused without the validation framework.
     *
     * @param value raw ISBN text, may contain hyphens or spaces
     * @return {@code true} when it is a well-formed ISBN-13 with a correct check digit
     */
    public static boolean isValidIsbn13(String value) {
        String digits = value.replaceAll("[\\s-]", "");
        if (!digits.matches("\\d{13}")) {
            return false; // wrong length or a non-digit character
        }
        int sum = 0;
        for (int i = 0; i < digits.length(); i++) {
            int digit = digits.charAt(i) - '0';
            // even positions (0, 2, ...) weigh 1, odd positions weigh 3
            sum += (i % 2 == 0) ? digit : digit * 3;
        }
        return sum % 10 == 0;
    }

    /**
     * {@inheritDoc}
     *
     * <p>{@code null} counts as valid: by Bean Validation convention every constraint except
     * {@code @NotNull}/{@code @NotBlank} ignores nulls, so "required" and "well-formed" stay
     * separate rules (and produce separate messages).
     */
    @Override
    public boolean isValid(String value, ConstraintValidatorContext context) {
        return value == null || isValidIsbn13(value);
    }
}
