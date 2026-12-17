package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import structural.flyweight.Forest;
import structural.flyweight.MemoryEstimate;

/**
 * flyweight.json, plus named bugs of the Flyweight lesson.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class FlyweightRegressionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final JsonNode FIXTURE = Fixtures.load("flyweight");

    /** Replays a script on one fresh forest. */
    private static List<Object> run(JsonNode ops) {
        Forest forest = new Forest();
        List<Object> out = new ArrayList<>();
        for (JsonNode op : ops) {
            switch (op.get(0).asText()) {
                case "plant" -> {
                    try {
                        forest.plantTree(op.get(1).asInt(), op.get(2).asInt(), op.get(3).asText(),
                                op.get(4).asText(), op.get(5).asText());
                        out.add(null);
                    } catch (IllegalArgumentException e) {
                        out.add(Fixtures.ERROR);
                    }
                }
                case "tree_count" -> out.add(forest.treeCount());
                case "type_count" -> out.add(forest.typeCount());
                case "draw" -> out.add(forest.draw());
                case "memory" -> {
                    MemoryEstimate m = forest.memoryEstimate();
                    out.add(List.of(m.withFlyweight(), m.withoutFlyweight(), m.saved()));
                }
                default -> throw new AssertionError("unknown op " + op);
            }
        }
        return out;
    }

    @Test
    void costModelConstantsMatchTheFixture() {
        assertEquals(FIXTURE.get("coordinate_bytes").asInt(), Forest.COORDINATE_BYTES);
        assertEquals(FIXTURE.get("reference_bytes").asInt(), Forest.REFERENCE_BYTES);
    }

    @TestFactory
    Stream<DynamicTest> flyweightCases() {
        return StreamSupport.stream(FIXTURE.get("cases").spliterator(), false)
                .map(c -> DynamicTest.dynamicTest(c.get("name").asText(),
                        () -> assertEquals(c.get("expected").toString(),
                                MAPPER.valueToTree(run(c.get("ops"))).toString())));
    }

    @Test
    void cacheKeyMustNotConcatenateFields() {
        // Bug: keying the cache by name + color + texture merged ("ab","c","d") with ("a","bc","d").
        Forest forest = new Forest();
        forest.plantTree(0, 0, "ab", "c", "d");
        forest.plantTree(0, 0, "a", "bc", "d");
        assertEquals(2, forest.typeCount());
        assertEquals("a [bc, d] at (0, 0)", forest.draw().get(1));
    }

    @Test
    void rejectedPlantMustNotLeaveATypeInTheCache() {
        // Bug: creating the TreeType before validating left a half-made type behind.
        Forest forest = new Forest();
        assertThrows(IllegalArgumentException.class, () -> forest.plantTree(0, 0, "Oak", "green", " "));
        assertEquals(0, forest.typeCount());
    }
}
