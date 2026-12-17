package unit;

import static org.assertj.core.api.Assertions.assertThat;

import com.tutorials.springboot2.autoconfig.IsbnValidator;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import support.SampleBooks;

/**
 * Unit tests of the plain-Java {@link IsbnValidator}: no Spring involved, so they run in milliseconds.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class IsbnValidatorTest {

    private final IsbnValidator strict = new IsbnValidator(true);
    private final IsbnValidator lenient = new IsbnValidator(false);

    /** Real ISBNs from the sample data must pass, with or without hyphens. */
    @ParameterizedTest
    @ValueSource(strings = {"978-0-13-468599-1", "9780134685991", "978 0 13 475759 9", "0-306-40615-2", "080442957X"})
    void acceptsWellFormedIsbnsWithCorrectCheckDigit(String isbn) {
        assertThat(strict.isValid(isbn)).isTrue();
    }

    @Test
    void rejectsWrongCheckDigitWhenStrict() {
        // Last digit changed from 1 to 2.
        assertThat(strict.isValid("978-0-13-468599-2")).isFalse();
    }

    @Test
    void lenientValidatorIgnoresCheckDigitButNotShape() {
        assertThat(lenient.isValid("978-0-13-468599-2")).isTrue();
        assertThat(lenient.isValid("12345")).isFalse();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"abc", "978013468599", "97801346859911", "X123456789"})
    void rejectsMalformedInput(String isbn) {
        assertThat(strict.isValid(isbn)).isFalse();
    }

    @Test
    void normaliseStripsHyphensSpacesAndUppercasesX() {
        assertThat(strict.normalise(" 0-8044-2957-x")).isEqualTo("080442957X");
        assertThat(strict.normalise(SampleBooks.REFACTORING_ISBN)).isEqualTo("9780134757599");
        assertThat(strict.normalise(null)).isNull();
    }
}
