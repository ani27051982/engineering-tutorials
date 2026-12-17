package regression.datastructures;

import datastructures.binarysearchtree.BinarySearchTree;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.Map;
import java.util.stream.Stream;

/**
 * Replays the operation scripts in {@code datastructures/binarysearchtree.json}
 * against {@link BinarySearchTree}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BinarySearchTreeFixturesTest {

    @TestFactory
    Stream<DynamicTest> binarySearchTreeScripts() {
        return Fixtures.scriptTests("datastructures/binarysearchtree.json", () -> {
            BinarySearchTree<Integer> t = new BinarySearchTree<>();
            return Map.of(
                    "insert", op -> t.insert(op.get(1).asInt()),
                    "contains", op -> t.contains(op.get(1).asInt()),
                    "remove", op -> t.remove(op.get(1).asInt()),
                    "min", op -> t.min(),
                    "max", op -> t.max(),
                    "height", op -> t.height(),
                    "size", op -> t.size(),
                    "inorder", op -> t.inorder(),
                    "preorder", op -> t.preorder());
        });
    }
}
