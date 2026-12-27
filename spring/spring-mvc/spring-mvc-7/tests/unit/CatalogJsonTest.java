package unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;

import com.tutorials.springmvc7.catalog.Genre;
import com.tutorials.springmvc7.jackson3.CatalogJson;
import com.tutorials.springmvc7.query.BookQuery;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Unit tests of the Jackson 3 setup: the custom module, built-in java.time support, unchecked
 * exceptions and the immutable mapper.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CatalogJsonTest {

    private final JsonMapper mapper = CatalogJson.mapper();

    /** The ValueSerializer writes enums in lower case. */
    @Test
    void genreIsWrittenInLowerCase() {
        assertThat(mapper.writeValueAsString(Genre.SOFTWARE)).isEqualTo("\"software\"");
    }

    /** The ValueDeserializer accepts any case. */
    @Test
    void genreIsReadCaseInsensitively() {
        assertThat(mapper.readValue("\"History\"", Genre.class)).isEqualTo(Genre.HISTORY);
    }

    /** Jackson 3 exceptions are unchecked: no try/catch needed, but they still carry details. */
    @Test
    void unknownGenreFailsWithUncheckedMismatchedInput() {
        assertThatThrownBy(() -> mapper.readValue("\"poetry\"", Genre.class))
                .isInstanceOf(MismatchedInputException.class)
                .isInstanceOf(JacksonException.class)
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("unknown genre 'poetry'");
    }

    /** java.time works without a module, and dates are ISO strings (no timestamps) by default. */
    @Test
    void localDateIsAnIsoStringWithoutAnyModule() {
        assertThat(mapper.writeValueAsString(LocalDate.of(2024, 3, 1))).isEqualTo("\"2024-03-01\"");
    }

    /** Unknown properties are ignored by this mapper, and records bind by constructor. */
    @Test
    void recordsBindAndUnknownPropertiesAreIgnored() {
        BookQuery query = mapper.readValue("{\"genre\":\"fiction\",\"limit\":2,\"colour\":\"blue\"}", BookQuery.class);
        assertThat(query.genre()).isEqualTo(Genre.FICTION);
        assertThat(query.limit()).isEqualTo(2);
        assertThat(query.author()).isNull();
        // Jackson 3 ships this way; Jackson 2 failed on unknown properties unless told otherwise.
        assertThat(JsonMapper.shared().isEnabled(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)).isFalse();
    }

    /** A JsonMapper never changes: rebuild() produces a modified COPY. */
    @Test
    void mapperIsImmutableAndRebuildMakesACopy() {
        JsonMapper strict = mapper.rebuild().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

        assertThat(strict).isNotSameAs(mapper);
        assertThat(mapper.isEnabled(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)).isFalse();
        assertThatThrownBy(() -> strict.readValue("{\"colour\":\"blue\"}", BookQuery.class))
                .isInstanceOf(JacksonException.class);
    }
}
