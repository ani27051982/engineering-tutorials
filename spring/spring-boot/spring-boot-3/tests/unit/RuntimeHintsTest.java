package unit;

import static org.assertj.core.api.Assertions.assertThat;

import com.tutorials.springboot3.aot.CatalogRuntimeHints;
import com.tutorials.springboot3.catalog.BookResponse;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.predicate.RuntimeHintsPredicates;

/**
 * Checks the AOT hints without building a native image: {@link RuntimeHintsPredicates} answer
 * "would GraalVM allow this at runtime?" for a populated {@link RuntimeHints} object.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class RuntimeHintsTest {

    private final RuntimeHints hints = new RuntimeHints();

    RuntimeHintsTest() {
        new CatalogRuntimeHints().registerHints(hints, getClass().getClassLoader());
    }

    @Test
    void welcomeTextResourceIsIncluded() {
        assertThat(RuntimeHintsPredicates.resource().forResource("catalog/welcome.txt")).accepts(hints);
        assertThat(RuntimeHintsPredicates.resource().forResource("catalog/other.txt")).rejects(hints);
    }

    @Test
    void responseRecordIsOpenForReflection() {
        assertThat(RuntimeHintsPredicates.reflection().onType(BookResponse.class)
                .withMemberCategory(MemberCategory.INVOKE_PUBLIC_METHODS)).accepts(hints);
    }
}
