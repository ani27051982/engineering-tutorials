package support;

import com.tutorials.springboot3.catalog.BookRequest;

/**
 * Valid sample data shared by the tests.
 *
 * @author Animesh Kumar Dubey
 */
public final class SampleBooks {

    /** "Refactoring" (2nd edition), hyphenated. */
    public static final String REFACTORING_ISBN = "978-0-13-475759-9";

    private SampleBooks() {
    }

    /**
     * Completes twelve digits with the ISBN-13 check digit, so every test can use unique ISBNs
     * (tests sharing a cached Spring context also share its in-memory database).
     *
     * @param twelveDigits first twelve digits
     * @return a valid ISBN-13
     */
    public static String isbn13(String twelveDigits) {
        int sum = 0;
        for (int i = 0; i < 12; i++) {
            int digit = twelveDigits.charAt(i) - '0';
            sum += (i % 2 == 0) ? digit : digit * 3;
        }
        return twelveDigits + ((10 - sum % 10) % 10);
    }

    /**
     * @param isbn   valid ISBN-13
     * @param title  title
     * @param author author
     * @return a request with 1 copy published in 2020
     */
    public static BookRequest book(String isbn, String title, String author) {
        return new BookRequest(isbn, title, author, 2020, 1);
    }

    /** @return a valid request for "Refactoring" */
    public static BookRequest refactoring() {
        return new BookRequest(REFACTORING_ISBN, "Refactoring", "Martin Fowler", 2018, 2);
    }
}
