package unit.algorithms.graphtraversal.connectedcomponents;

import algorithms.graphtraversal.connectedcomponents.ConnectedComponents;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link ConnectedComponents}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ConnectedComponentsTest {

    @Test
    void emptyAndSingleVertex() {
        assertEquals(List.of(), ConnectedComponents.connectedComponents(0, new int[][] {}));
        assertEquals(List.of(List.of(0)), ConnectedComponents.connectedComponents(1, new int[][] {}));
    }

    @Test
    void isolatedVerticesAreSingletons() {
        assertEquals(List.of(List.of(0), List.of(1, 3), List.of(2), List.of(4)),
                ConnectedComponents.connectedComponents(5, new int[][] {{3, 1}}));
        assertEquals(List.of(List.of(0), List.of(1), List.of(2)),
                ConnectedComponents.connectedComponents(3, new int[][] {{1, 1}}), "a self-loop joins nothing");
    }

    @Test
    void componentsAreSortedAndOrderedBySmallestVertex() {
        assertEquals(List.of(List.of(0, 3), List.of(1, 5), List.of(2, 4, 6)),
                ConnectedComponents.connectedComponents(7, new int[][] {{6, 2}, {2, 4}, {5, 1}, {3, 0}}));
    }

    @Test
    void edgeDirectionDoesNotMatter() {
        assertEquals(List.of(List.of(0, 1, 2)),
                ConnectedComponents.connectedComponents(3, new int[][] {{2, 1, 7}, {1, 0, 3}}));
    }

    @Test
    void invalidInputIsRejected() {
        assertThrows(IndexOutOfBoundsException.class, () -> ConnectedComponents.connectedComponents(3, new int[][] {{0, 3}}));
        assertThrows(IllegalArgumentException.class, () -> ConnectedComponents.connectedComponents(-2, new int[][] {}));
    }
}
