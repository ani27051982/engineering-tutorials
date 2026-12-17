package unit.algorithms.shortestpath.astar;

import algorithms.shortestpath.astar.AStar;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link AStar}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class AStarTest {

    private static int astar(String[] grid, int sr, int sc, int gr, int gc) {
        return AStar.astarGrid(grid, new int[] {sr, sc}, new int[] {gr, gc});
    }

    @Test
    void openGridCostsTheManhattanDistance() {
        assertEquals(4, astar(new String[] {"...", "...", "..."}, 0, 0, 2, 2));
        assertEquals(0, astar(new String[] {"."}, 0, 0, 0, 0));
        assertEquals(0, astar(new String[] {"..", ".."}, 1, 1, 1, 1));
    }

    @Test
    void wallsForceADetour() {
        assertEquals(6, astar(new String[] {"....", ".##.", ".#..", "...."}, 0, 0, 2, 2));
        assertEquals(10, astar(new String[] {".#...", ".#.#.", ".#.#.", "...#."}, 0, 0, 0, 4));
    }

    @Test
    @DisplayName("the heuristic points into a dead end, the answer is still optimal")
    void deadEndTowardTheGoal() {
        assertEquals(10, astar(new String[] {".......", "..###..", "....#..", "..###..", "......."}, 2, 3, 2, 5));
    }

    @Test
    void noPathOrWallEndpointsGiveMinusOne() {
        assertEquals(-1, astar(new String[] {".#.", ".#.", ".#."}, 0, 0, 0, 2));
        assertEquals(-1, astar(new String[] {"..", ".#"}, 0, 0, 1, 1));
        assertEquals(-1, astar(new String[] {"#.", ".."}, 0, 0, 1, 1));
        assertEquals(-1, astar(new String[] {"#"}, 0, 0, 0, 0));
    }

    @Test
    void outOfGridPositionsAreErrors() {
        assertThrows(IndexOutOfBoundsException.class, () -> astar(new String[] {"..", ".."}, 2, 0, 0, 0));
        assertThrows(IndexOutOfBoundsException.class, () -> astar(new String[] {"..", ".."}, 0, 0, 0, -1));
    }

    @Test
    void malformedGridsAreErrors() {
        assertThrows(IllegalArgumentException.class, () -> astar(new String[] {}, 0, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> astar(new String[] {""}, 0, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> astar(new String[] {"..", "."}, 0, 0, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> astar(new String[] {".x"}, 0, 0, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> AStar.astarGrid(new String[] {".."}, new int[] {0}, new int[] {0, 1}));
    }
}
