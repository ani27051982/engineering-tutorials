package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import structural.composite.Directory;
import structural.composite.File;
import structural.composite.Node;

/**
 * composite.json, plus named bugs of the Composite lesson.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class CompositeRegressionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Replays a script; the table maps names to the most recently created node. */
    private static List<Object> run(JsonNode ops) {
        Map<String, Node> nodes = new HashMap<>();
        List<Object> out = new ArrayList<>();
        for (JsonNode op : ops) {
            String kind = op.get(0).asText();
            String name = op.get(1).asText();
            try {
                out.add(switch (kind) {
                    case "dir" -> {
                        nodes.put(name, new Directory(name));
                        yield null;
                    }
                    case "file" -> {
                        nodes.put(name, new File(name, op.get(2).asLong()));
                        yield null;
                    }
                    case "add" -> {
                        nodes.get(name).add(nodes.get(op.get(2).asText()));
                        yield null;
                    }
                    case "size" -> nodes.get(name).size();
                    case "file_count" -> nodes.get(name).fileCount();
                    case "find" -> nodes.get(name).findByExtension(op.get(2).asText());
                    case "listing" -> nodes.get(name).listing();
                    default -> throw new AssertionError("unknown op " + op);
                });
            } catch (IllegalArgumentException | IllegalStateException | UnsupportedOperationException e) {
                out.add(Fixtures.ERROR);
            }
        }
        return out;
    }

    @TestFactory
    Stream<DynamicTest> compositeCases() {
        return StreamSupport.stream(Fixtures.load("composite").get("cases").spliterator(), false)
                .map(c -> DynamicTest.dynamicTest(c.get("name").asText(),
                        () -> assertEquals(c.get("expected").toString(),
                                MAPPER.valueToTree(run(c.get("ops"))).toString())));
    }

    @Test
    void findMustNotMatchAnExtensionInTheMiddleOfAName() {
        // Bug: name.contains(".txt") (or name.split("\\.")[1]) matched notes.txt.bak.
        Directory root = new Directory("r");
        root.add(new File("notes.txt.bak", 1));
        root.add(new File("archive.tar.gz", 1));
        assertEquals(List.of(), root.findByExtension("txt"));
        assertEquals(List.of(), root.findByExtension("tar"));
    }

    @Test
    void addingAnAncestorMustFailInsteadOfOverflowingTheStack() {
        // Bug: checking only child == this let c.add(a) close the cycle a -> b -> c -> a.
        Directory a = new Directory("a");
        Directory b = new Directory("b");
        Directory c = new Directory("c");
        a.add(b);
        b.add(c);
        assertThrows(IllegalStateException.class, () -> c.add(a));
        assertEquals(0, a.size());
    }

    @Test
    void listingOrderMustBeOrdinalNotInsertionOrCaseFolded() {
        // Bug: insertion order (or String.CASE_INSENSITIVE_ORDER) made listings differ between languages.
        Directory root = new Directory("r");
        for (String name : List.of("b", "B", "a", "A")) {
            root.add(new File(name, 0));
        }
        assertEquals(List.of("r/ (0 B)", "  A (0 B)", "  B (0 B)", "  a (0 B)", "  b (0 B)"), root.listing());
    }
}
