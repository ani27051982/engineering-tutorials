package regression.datastructures;

import datastructures.balancedtree.AvlTree;
import datastructures.balancedtree.RedBlackTree;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestFactory;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Replays {@code datastructures/balancedtree.json}: {@code avl} against {@link AvlTree} and
 * {@code redblack} against {@link RedBlackTree}. The fixtures compare exact shapes (preorder,
 * colours), so they pin down every rotation and fix-up case, both mirror images.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BalancedTreeFixturesTest {

    @TestFactory
    Stream<DynamicTest> avlScripts() {
        return DsFixtureScripts.scripts("balancedtree", "avl", args -> {
            AvlTree<Integer> t = new AvlTree<>();
            return Map.ofEntries(
                    Map.entry("insert", op -> t.insert(op.get(1).asInt())),
                    Map.entry("remove", op -> t.remove(op.get(1).asInt())),
                    Map.entry("contains", op -> t.contains(op.get(1).asInt())),
                    Map.entry("size", op -> t.size()),
                    Map.entry("height", op -> t.height()),
                    Map.entry("min", op -> t.min()),
                    Map.entry("max", op -> t.max()),
                    Map.entry("inorder", op -> t.inorder()),
                    Map.entry("preorder", op -> t.preorder()),
                    Map.entry("validate", op -> t.validate()));
        });
    }

    @TestFactory
    Stream<DynamicTest> redBlackScripts() {
        return DsFixtureScripts.scripts("balancedtree", "redblack", args -> {
            RedBlackTree<Integer> t = new RedBlackTree<>();
            return Map.ofEntries(
                    Map.entry("insert", op -> t.insert(op.get(1).asInt())),
                    Map.entry("remove", op -> t.remove(op.get(1).asInt())),
                    Map.entry("contains", op -> t.contains(op.get(1).asInt())),
                    Map.entry("size", op -> t.size()),
                    Map.entry("height", op -> t.height()),
                    Map.entry("black_height", op -> t.blackHeight()),
                    Map.entry("min", op -> t.min()),
                    Map.entry("max", op -> t.max()),
                    Map.entry("inorder", op -> t.inorder()),
                    Map.entry("preorder_colors", op -> t.preorderColors().stream()
                            .map(cv -> List.<Object>of(cv.value(), cv.color().symbol())).toList()),
                    Map.entry("validate", op -> t.validate()));
        });
    }
}
