package unit;

import static org.assertj.core.api.Assertions.assertThat;

import com.tutorials.springboot3.catalog.Isbn;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Unit tests of the ISBN-13 helper.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class IsbnTest {

    @ParameterizedTest
    @ValueSource(strings = {"978-0-13-468599-1", "9780134757599", "978 1 61729 545 4"})
    void acceptsValidIsbn13(String isbn) {
        assertThat(Isbn.isValid13(isbn)).isTrue();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"978-0-13-468599-2", "0306406152", "97801346859911", "978013468599X"})
    void rejectsInvalidInput(String isbn) {
        assertThat(Isbn.isValid13(isbn)).isFalse();
    }

    @Test
    void normaliseRemovesHyphensAndSpaces() {
        assertThat(Isbn.normalise("978-0 13-468599-1")).isEqualTo("9780134685991");
    }
}
