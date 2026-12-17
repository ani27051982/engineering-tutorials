package regression.datastructures;

import com.fasterxml.jackson.databind.JsonNode;
import datastructures.matrix.Matrix;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Replays every key of {@code datastructures/matrix.json} against {@link Matrix}. Inputs are
 * read inside the checked call, so an invalid matrix ({@code [[]]}, ragged rows) yields
 * {@code "error"} for every operation, as the contract requires.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class MatrixFixturesTest {

    @TestFactory
    Stream<DynamicTest> add() {
        return functionCases("add", c -> matrix(c, "a").add(matrix(c, "b")).toArray());
    }

    @TestFactory
    Stream<DynamicTest> multiply() {
        return functionCases("multiply", c -> matrix(c, "a").multiply(matrix(c, "b")).toArray());
    }

    @TestFactory
    Stream<DynamicTest> transpose() {
        return functionCases("transpose", c -> matrix(c, "a").transpose().toArray());
    }

    @TestFactory
    Stream<DynamicTest> rotateClockwise() {
        return functionCases("rotate_clockwise", c -> matrix(c, "a").rotateClockwise().toArray());
    }

    @TestFactory
    Stream<DynamicTest> spiralOrder() {
        return functionCases("spiral_order", c -> matrix(c, "a").spiralOrder());
    }

    @TestFactory
    Stream<DynamicTest> searchSorted() {
        return functionCases("search_sorted", c -> matrix(c, "a").searchSorted(c.get("target").asInt()));
    }

    private static Matrix matrix(JsonNode testCase, String field) {
        return Matrix.of(Fixtures.intMatrix(testCase.get(field)));
    }

    private static Stream<DynamicTest> functionCases(String key, Function<JsonNode, Object> call) {
        return DsFixtureScripts.cases("matrix", key).map(c -> DynamicTest.dynamicTest(
                "matrix." + key + ": " + c,
                () -> Fixtures.assertJsonEquals(c.get("expected"),
                        DsFixtureScripts.outcome(() -> call.apply(c)), key + " " + c)));
    }
}
