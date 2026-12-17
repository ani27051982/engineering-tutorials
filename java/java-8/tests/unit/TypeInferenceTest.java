package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java8.typeinference.TargetTypeInferenceExample;
import java.util.Arrays;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link TargetTypeInferenceExample}: the calls only compile because Java 8
 * infers types from the target, so passing is the main assertion.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class TypeInferenceTest {

    @Test
    void inferenceFromMethodArgumentPosition() {
        assertEquals(0, TargetTypeInferenceExample.emptyListAsArgument());
        assertEquals(2, TargetTypeInferenceExample.nestedInference());
    }

    @Test
    void lambdaTypedFromParameter() {
        assertEquals(9, (int) TargetTypeInferenceExample.apply(s -> s.length(), "inference"));
    }

    @Test
    void explicitlyTypedLambdaBeforeReversed() {
        assertEquals(Arrays.asList("ccc", "bb", "a"), TargetTypeInferenceExample.longestFirst(Arrays.asList("bb", "ccc", "a")));
    }
}
