package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java8.lambdas.EffectivelyFinalExample;
import com.tutorials.java8.lambdas.LambdaExample;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the lambda lessons: {@link LambdaExample} and {@link EffectivelyFinalExample}.
 *
 * <p>They pin that a lambda behaves exactly like the anonymous class it replaces, that every
 * syntax form works, and how captured values behave.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LambdasTest {

    private final List<String> names = Arrays.asList("Charlotte", "Bo", "Ann", "Dmitri");

    @Test
    void lambdaSortMatchesAnonymousClassSort() {
        // Same comparator logic written two ways must give the same order.
        assertEquals(LambdaExample.sortByLengthAnonymousClass(names), LambdaExample.sortByLengthLambda(names));
        assertEquals(Arrays.asList("Bo", "Ann", "Dmitri", "Charlotte"), LambdaExample.sortByLengthLambda(names));
    }

    @Test
    void sortDoesNotModifyInputAndHandlesEmptyList() {
        List<String> input = Arrays.asList("ccc", "a");
        LambdaExample.sortByLengthLambda(input);
        assertEquals(Arrays.asList("ccc", "a"), input); // the method sorts a copy
        assertEquals(Collections.emptyList(), LambdaExample.sortByLengthLambda(Collections.<String>emptyList()));
    }

    @Test
    void everySyntaxFormProducesItsResult() {
        List<String> lines = LambdaExample.syntaxForms();
        assertEquals(5, lines.size());
        assertTrue(lines.get(0).endsWith("=> hello"));
        assertTrue(lines.get(1).endsWith("=> 42"));
        assertTrue(lines.get(2).endsWith("=> 5"));
        assertTrue(lines.get(3).endsWith("=> 20"));
        assertTrue(lines.get(4).endsWith("=> SHOUT"));
    }

    @Test
    void sameLambdaTextFitsTwoTargetTypes() throws Exception {
        assertEquals("done/done", LambdaExample.sameLambdaDifferentTargets());
    }

    @Test
    void thisMeansEnclosingInstanceInLambdaButNotInAnonymousClass() {
        assertArrayEquals(new String[] {"LambdaExample-instance", "anonymous Supplier object"},
                LambdaExample.describeThis());
    }

    @Test
    void effectivelyFinalLocalIsCaptured() {
        assertEquals("Hi, world!", EffectivelyFinalExample.captureEffectivelyFinal("Hi").get());
    }

    @Test
    void holderAndStreamCountsAgree() {
        List<String> words = Arrays.asList("lambda", "is", "a", "compact", "function");
        assertEquals(3, EffectivelyFinalExample.countLongWordsWithHolder(words, 5));
        assertEquals(3L, EffectivelyFinalExample.countLongWordsWithStream(words, 5));
        // Edge: nothing qualifies.
        assertEquals(0, EffectivelyFinalExample.countLongWordsWithHolder(words, 100));
    }

    @Test
    void eachIterationCapturesItsOwnSnapshot() {
        assertEquals(Arrays.asList(0, 10, 20), EffectivelyFinalExample.capturePerIteration(3));
        assertTrue(EffectivelyFinalExample.capturePerIteration(0).isEmpty());
    }
}
