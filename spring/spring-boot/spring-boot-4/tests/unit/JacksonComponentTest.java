package unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import com.tutorials.springboot4.catalog.Genre;
import com.tutorials.springboot4.jackson3.GenreJacksonComponent;
import com.tutorials.springboot4.versioning.BookV2;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.http.ProblemDetail;

import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;

/**
 * Unit tests of the Jackson 3 pieces without Spring: the {@code @JacksonComponent}'s nested
 * serializer/deserializer registered by hand on a {@link JsonMapper}, and the effect of the
 * {@code SORT_PROPERTIES_ALPHABETICALLY} default that the application's customizer turns off.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class JacksonComponentTest {

    /** What Boot does for us: a module holding the component's (de)serializers. */
    private static final JsonMapper MAPPER = JsonMapper.builder()
            .addModule(new SimpleModule()
                    .addSerializer(Genre.class, new GenreJacksonComponent.Serializer())
                    .addDeserializer(Genre.class, new GenreJacksonComponent.Deserializer()))
            .build();

    /** Lower case on the way out. */
    @Test
    void serializerWritesLowerCase() {
        assertThat(MAPPER.writeValueAsString(Genre.FICTION)).isEqualTo("\"fiction\"");
    }

    /** Any case on the way in, unknown values rejected with an unchecked exception. */
    @Test
    void deserializerIsLenientOnCaseButStrictOnValues() {
        assertThat(MAPPER.readValue("\"SoFtWaRe\"", Genre.class)).isEqualTo(Genre.SOFTWARE);
        assertThatThrownBy(() -> MAPPER.readValue("\"poetry\"", Genre.class))
                .isInstanceOf(MismatchedInputException.class);
    }

    /** Records keep declaration order whatever the sorting setting. */
    @Test
    void recordsKeepDeclarationOrder() {
        String json = MAPPER.writeValueAsString(new BookV2(1, "9780134685991", "T", null, List.of("A"), 2018, Genre.SOFTWARE));
        assertThat(json).startsWith("{\"id\":1,\"isbn\":");
    }

    /** Jackson 3 sorts plain classes alphabetically by default: why the app disables it. */
    @Test
    void jackson3SortsPlainClassesAlphabeticallyByDefault() {
        assertThat(JsonMapper.builder().build().isEnabled(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)).isTrue();
        String sorted = JsonMapper.builder().build().writeValueAsString(new Pair("b", "a"));
        String unsorted = JsonMapper.builder().disable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY).build()
                .writeValueAsString(new Pair("b", "a"));
        assertThat(sorted).isEqualTo("{\"alpha\":\"a\",\"zulu\":\"b\"}");
        assertThat(unsorted).isEqualTo("{\"zulu\":\"b\",\"alpha\":\"a\"}");
    }

    /** ProblemDetail is a plain class: that is where the sorting is visible in this app. */
    @Test
    void problemDetailIsAPlainClass() {
        assertThat(ProblemDetail.class.isRecord()).isFalse();
    }

    /** A plain class (not a record) with fields declared in non-alphabetical order. */
    public static class Pair {
        private final String zulu;
        private final String alpha;

        Pair(String zulu, String alpha) {
            this.zulu = zulu;
            this.alpha = alpha;
        }

        /** @return the first-declared property */
        public String getZulu() {
            return zulu;
        }

        /** @return the second-declared property */
        public String getAlpha() {
            return alpha;
        }
    }
}
