package unit.algorithms.graphordering.kosaraju;

import algorithms.graphordering.kosaraju.Kosaraju;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link Kosaraju}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class KosarajuTest {

    @Test
    void classicThreeComponents() {
        int[][] edges = {{0, 1}, {1, 2}, {2, 0}, {2, 3}, {3, 4}, {4, 5}, {5, 3}, {6, 5}, {6, 7}, {7, 6}};
        assertEquals(List.of(List.of(0, 1, 2), List.of(3, 4, 5), List.of(6, 7)), Kosaraju.kosaraju(8, edges));
    }

    @Test
    void dagGivesSingletons() {
        assertEquals(List.of(List.of(0), List.of(1), List.of(2), List.of(3)),
                Kosaraju.kosaraju(4, new int[][] {{0, 1}, {0, 2}, {1, 3}, {2, 3}}));
    }

    @Test
    void oneBigCycle() {
        assertEquals(List.of(List.of(0, 1, 2, 3, 4)), Kosaraju.kosaraju(5, new int[][] {{0, 1}, {1, 2}, {2, 3}, {3, 4}, {4, 0}}));
    }

    @Test
    @DisplayName("a one-way link between two cycles does not merge them")
    void cyclesJoinedOneWay() {
        int[][] edges = {{3, 4}, {4, 3}, {0, 1}, {1, 2}, {2, 0}, {2, 3}, {5, 5}};
        assertEquals(List.of(List.of(0, 1, 2), List.of(3, 4), List.of(5)), Kosaraju.kosaraju(6, edges));
    }

    @Test
    void componentsReachedFromAHighVertexFirst() {
        assertEquals(List.of(List.of(0), List.of(1, 3), List.of(2, 4)),
                Kosaraju.kosaraju(5, new int[][] {{4, 2}, {2, 4}, {1, 3}, {3, 1}, {0, 4}}));
    }

    @Test
    void emptyGraphAndSelfLoop() {
        assertEquals(List.of(), Kosaraju.kosaraju(0, new int[][] {}));
        assertEquals(List.of(List.of(0), List.of(1)), Kosaraju.kosaraju(2, new int[][] {{0, 0}, {0, 1}}));
    }

    @Test
    void invalidInputIsRejected() {
        assertThrows(IndexOutOfBoundsException.class, () -> Kosaraju.kosaraju(2, new int[][] {{0, 2}}));
        assertThrows(IllegalArgumentException.class, () -> Kosaraju.kosaraju(-1, new int[][] {}));
    }
}
