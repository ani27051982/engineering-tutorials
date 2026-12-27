package unit;

import com.tutorials.springmvc5.rest.BookRequest;
import com.tutorials.springmvc5.validation.IsbnValidator;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.validation.ConstraintViolation;
import javax.validation.Validation;
import javax.validation.Validator;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for the custom {@code @ValidIsbn} constraint, both as a pure function and through
 * a real Bean Validation {@link Validator} (Hibernate Validator) on {@link BookRequest}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class IsbnValidatorTest {

    /** A standalone validator: the same engine Spring MVC uses for @Valid. */
    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @ParameterizedTest
    @ValueSource(strings = {"9780134685991", "978-0-321-34960-6", "978 1 61729 757 1"})
    void acceptsCorrectIsbn13(String isbn) {
        assertThat(IsbnValidator.isValidIsbn13(isbn)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"9780134685992", "978013468599", "97801346859X1", ""})
    void rejectsWrongChecksumLengthOrCharacters(String isbn) {
        assertThat(IsbnValidator.isValidIsbn13(isbn)).isFalse();
    }

    @Test
    void validRequestHasNoViolations() {
        BookRequest request = new BookRequest("Clean Code", "Robert C. Martin", "9780132350884", 2008);
        assertThat(validator.validate(request)).isEmpty();
    }

    @Test
    void theNulCharacterIsRejected() {
        // JSON may contain "\\u0000", PostgreSQL text may not: the INSERT would fail.
        BookRequest request = new BookRequest("a\0b", "\0", "9780132350884", 2008);
        assertThat(validator.validate(request)).extracting(v -> v.getPropertyPath() + " " + v.getMessage())
                .contains("title must not contain the NUL character", "author must not contain the NUL character");
    }

    @Test
    void everyBrokenRuleIsReportedPerField() {
        BookRequest request = new BookRequest(" ", "Someone", "123", 1200);
        Set<ConstraintViolation<BookRequest>> violations = validator.validate(request);
        // One violation each for title (blank), isbn (checksum) and year (too old).
        assertThat(violations.stream().map(v -> v.getPropertyPath().toString()).collect(Collectors.toSet()))
                .containsExactlyInAnyOrder("title", "isbn", "year");
    }
}
