package unit;

import com.tutorials.springmvc6.multipart.CoverMetadata;
import com.tutorials.springmvc6.rest.BookRequest;
import com.tutorials.springmvc6.validation.IsbnValidator;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for Jakarta Bean Validation on records: constraints written on record components
 * are enforced, and the custom ISBN check still works after the javax to jakarta move.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ValidationTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @ParameterizedTest
    @ValueSource(strings = {"9780134685991", "978-0-321-34960-6"})
    void acceptsValidIsbn(String isbn) {
        assertThat(IsbnValidator.isValidIsbn13(isbn)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"9780134685992", "12345", "abcdefghijklm"})
    void rejectsInvalidIsbn(String isbn) {
        assertThat(IsbnValidator.isValidIsbn13(isbn)).isFalse();
    }

    @Test
    void constraintsOnRecordComponentsAreEnforced() {
        var violations = validator.validate(new BookRequest("", "Author", "123", null));
        assertThat(violations.stream().map(ConstraintViolation::getPropertyPath).map(Object::toString)
                .collect(Collectors.toSet())).containsExactlyInAnyOrder("title", "isbn", "year");
    }

    @Test
    void textMadeOfUnicodeSpacesIsBlank() {
        // @NotBlank uses String.trim(), which keeps U+2003 (EM SPACE); the record strips it first.
        var violations = validator.validate(new BookRequest("\u2003", "\u2003 ", "9780132350884", 2008));
        assertThat(violations.stream().map(ConstraintViolation::getPropertyPath).map(Object::toString)
                .collect(Collectors.toSet())).containsExactlyInAnyOrder("title", "author");
    }

    @Test
    void theNulCharacterIsRejected() {
        // JSON may contain "\\u0000", PostgreSQL text may not: the INSERT would fail.
        assertThat(validator.validate(new BookRequest("a\0b", "a\0b", "9780132350884", 2008)))
                .extracting(v -> v.getPropertyPath() + " " + v.getMessage())
                .containsExactlyInAnyOrder("title must not contain the NUL character", "author must not contain the NUL character");
    }

    @Test
    void validRecordHasNoViolations() {
        assertThat(validator.validate(new BookRequest("Clean Code", "Robert C. Martin", "9780132350884", 2008))).isEmpty();
        assertThat(validator.validate(new CoverMetadata("A blue cover", null))).isEmpty();
    }
}
