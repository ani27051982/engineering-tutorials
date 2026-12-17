package support;

import com.tutorials.springboot2.catalog.BookRequest;

/**
 * Valid sample requests shared by the tests, so every suite talks about the same books.
 * All ISBNs have correct check digits.
 *
 * @author Animesh Kumar Dubey
 */
public final class SampleBooks {

    /** ISBN-13 of "Refactoring" (2nd edition), with hyphens. */
    public static final String REFACTORING_ISBN = "978-0-13-475759-9";

    /** The ISBN-10 used as the example on Wikipedia's ISBN page. */
    public static final String VALID_ISBN_10 = "0-306-40615-2";

    private SampleBooks() {
    }

    /**
     * Builds a valid ISBN-13 from its first twelve digits by computing the check digit, so each
     * test can use its own unique ISBN (tests that share a Spring context also share its database).
     *
     * @param twelveDigits the first twelve digits, e.g. "979000000001"
     * @return the thirteen-digit ISBN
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
     * @param isbn   a valid ISBN
     * @param title  title
     * @param author author
     * @return a valid request with 1 copy published in 2020
     */
    public static BookRequest book(String isbn, String title, String author) {
        return new BookRequest(isbn, title, author, 2020, 1);
    }

    /** @return a valid request for "Refactoring" by Martin Fowler */
    public static BookRequest refactoring() {
        return new BookRequest(REFACTORING_ISBN, "Refactoring", "Martin Fowler", 2018, 2);
    }

    /** @return a valid request for "Domain-Driven Design" by Eric Evans */
    public static BookRequest ddd() {
        return new BookRequest("978-0-321-12521-7", "Domain-Driven Design", "Eric Evans", 2003, 1);
    }
}
