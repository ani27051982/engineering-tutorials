package regression.datastructures;

import datastructures.binarytree.BinaryTree;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;
import regression.support.Fixtures;

import java.util.Map;
import java.util.stream.Stream;

/**
 * Replays {@code datastructures/binarytree.json}: the operation scripts under {@code cases} and
 * the construction round trips under {@code from_level_order}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BinaryTreeFixturesTest {

    @TestFactory
    Stream<DynamicTest> binaryTreeScripts() {
        return DsFixtureScripts.scripts("binarytree", "cases", args -> {
            BinaryTree<Integer> t = new BinaryTree<>(DsFixtureScripts.nullableInts(args.get(0)));
            return Map.ofEntries(
                    Map.entry("size", op -> t.size()),
                    Map.entry("height", op -> t.height()),
                    Map.entry("preorder", op -> t.preorder()),
                    Map.entry("inorder", op -> t.inorder()),
                    Map.entry("postorder", op -> t.postorder()),
                    Map.entry("preorder_iterative", op -> t.preorderIterative()),
                    Map.entry("inorder_iterative", op -> t.inorderIterative()),
                    Map.entry("postorder_iterative", op -> t.postorderIterative()),
                    Map.entry("level_order", op -> t.levelOrder()),
                    Map.entry("mirror", op -> { t.mirror(); return null; }),
                    Map.entry("to_level_order", op -> t.toLevelOrder()),
                    Map.entry("lca", op -> t.lca(op.get(1).asInt(), op.get(2).asInt())));
        });
    }

    @TestFactory
    Stream<DynamicTest> fromLevelOrder() {
        return DsFixtureScripts.cases("binarytree", "from_level_order").map(c -> DynamicTest.dynamicTest(
                "binarytree.from_level_order: " + c.get("level_order"),
                () -> Fixtures.assertJsonEquals(c.get("expected"),
                        DsFixtureScripts.outcome(() ->
                                new BinaryTree<>(DsFixtureScripts.nullableInts(c.get("level_order"))).toLevelOrder()),
                        "level_order " + c.get("level_order"))));
    }
}
