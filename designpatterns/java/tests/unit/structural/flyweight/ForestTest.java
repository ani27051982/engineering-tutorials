package unit.structural.flyweight;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import structural.flyweight.Forest;
import structural.flyweight.MemoryEstimate;
import structural.flyweight.Tree;
import structural.flyweight.TreeFactory;
import structural.flyweight.TreeType;

/**
 * Unit tests for Forest.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ForestTest {

    @Test
    void factoryReturnsTheSameObjectForTheSameFields() {
        TreeFactory factory = new TreeFactory();
        TreeType first = factory.getTreeType("Oak", "green", "rough");
        assertSame(first, factory.getTreeType("Oak", "green", "rough"));
        assertNotSame(first, factory.getTreeType("Oak", "green", "smooth"));
        assertEquals(2, factory.typeCount());
    }

    @Test
    void treesKeepOnlyPositionAndAReference() {
        Forest forest = new Forest();
        Tree a = forest.plantTree(1, 2, "Oak", "green", "rough");
        Tree b = forest.plantTree(-3, 0, "Oak", "green", "rough");
        assertSame(a.type(), b.type());
        assertEquals(3, Tree.class.getRecordComponents().length);
        assertEquals(List.of("Oak [green, rough] at (1, 2)", "Oak [green, rough] at (-3, 0)"), forest.draw());
    }

    @ParameterizedTest
    @CsvSource(value = {"'',green,rough", "Oak,' ',rough", "Oak,green,''"})
    void blankFieldsAreRejectedBeforeCaching(String name, String color, String texture) {
        Forest forest = new Forest();
        assertThrows(IllegalArgumentException.class, () -> forest.plantTree(0, 0, name, color, texture));
        assertEquals(List.of(0, 0), List.of(forest.treeCount(), forest.typeCount()));
    }

    @Test
    void memoryEstimateModel() {
        Forest forest = new Forest();
        assertEquals(new MemoryEstimate(0, 0), forest.memoryEstimate());
        for (int i = 0; i < 5; i++) {
            forest.plantTree(i, i, "Oak", "green", "rough"); // intrinsic 3 + 5 + 5 = 13 bytes
        }
        MemoryEstimate estimate = forest.memoryEstimate();
        assertEquals(5 * 24 + 13, estimate.withFlyweight());
        assertEquals(5 * (16 + 13), estimate.withoutFlyweight());
        assertEquals(12, estimate.saved());
    }

    @Test
    void forestsCanShareOneFactory() {
        TreeFactory factory = new TreeFactory();
        Forest north = new Forest(factory);
        Forest south = new Forest(factory);
        north.plantTree(0, 0, "Pine", "green", "needles");
        south.plantTree(5, 5, "Pine", "green", "needles");
        assertSame(north.factory(), south.factory());
        assertEquals(1, factory.typeCount());
        assertEquals(List.of(1, 1), List.of(north.typeCount(), south.typeCount()));
    }
}
