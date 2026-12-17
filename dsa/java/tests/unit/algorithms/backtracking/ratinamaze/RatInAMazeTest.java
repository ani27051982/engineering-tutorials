package unit.algorithms.backtracking.ratinamaze;

import algorithms.backtracking.ratinamaze.RatInAMaze;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link RatInAMaze}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class RatInAMazeTest {

    @Test
    void classic() {
        int[][] maze = {{1, 0, 0, 0}, {1, 1, 0, 1}, {1, 1, 0, 0}, {0, 1, 1, 1}};
        assertEquals(List.of("DDRDRR", "DRDDRR"), RatInAMaze.ratInMaze(maze));
    }

    @Test
    void oneByOne() {
        assertEquals(List.of(""), RatInAMaze.ratInMaze(new int[][] {{1}}));
        assertEquals(List.of(), RatInAMaze.ratInMaze(new int[][] {{0}}));
    }

    @Test
    void blockedStartOrEnd() {
        assertEquals(List.of(), RatInAMaze.ratInMaze(new int[][] {{0, 1}, {1, 1}}));
        assertEquals(List.of(), RatInAMaze.ratInMaze(new int[][] {{1, 1}, {1, 0}}));
    }

    @Test
    @DisplayName("an open 3x3 grid has 12 simple paths, all sorted")
    void open3x3() {
        List<String> paths = RatInAMaze.ratInMaze(new int[][] {{1, 1, 1}, {1, 1, 1}, {1, 1, 1}});
        assertEquals(12, paths.size());
        assertEquals(paths.stream().sorted().toList(), paths);
    }

    @Test
    void rectangularGridNeedingUpAndLeft() {
        int[][] maze = {
            {1, 0, 1, 1, 1},
            {1, 0, 1, 0, 1},
            {1, 1, 1, 0, 1},
        };
        assertEquals(List.of("DDRRUURRDD"), RatInAMaze.ratInMaze(maze));
    }

    @Test
    void rejectsBadGrids() {
        assertThrows(IllegalArgumentException.class, () -> RatInAMaze.ratInMaze(new int[][] {}));
        assertThrows(IllegalArgumentException.class, () -> RatInAMaze.ratInMaze(new int[][] {{}}));
        assertThrows(IllegalArgumentException.class, () -> RatInAMaze.ratInMaze(new int[][] {{1, 1}, {1}}));
        assertThrows(IllegalArgumentException.class, () -> RatInAMaze.ratInMaze(new int[][] {{1, 2}, {1, 1}}));
    }
}
