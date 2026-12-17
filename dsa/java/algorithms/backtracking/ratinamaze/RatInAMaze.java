package algorithms.backtracking.ratinamaze;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Rat in a maze: every simple path from the top-left to the bottom-right cell of a 0/1 grid,
 * moving up, down, left and right through open (1) cells. O(4^(rows*cols)) worst case.
 *
 * @author Animesh Kumar Dubey
 */
public final class RatInAMaze {

    /** Moves in the order they are tried: D, L, R, U (alphabetical, so output comes sorted). */
    private static final char[] MOVE = {'D', 'L', 'R', 'U'};
    private static final int[] DR = {1, 0, 0, -1};
    private static final int[] DC = {0, -1, 1, 0};

    private RatInAMaze() {
        // static helpers only
    }

    /**
     * All paths from {@code (0, 0)} to {@code (rows-1, cols-1)} as move strings over
     * {@code D, L, R, U}, sorted ascending.
     *
     * <p>Depth-first search that marks a cell on entry and unmarks it on exit, so a cell
     * appears at most once in a path but can be reused by other paths. Trying D, L, R, U in
     * that (alphabetical) order already yields the paths sorted; they are sorted anyway so the
     * contract does not depend on it. A blocked start or end gives no path; a 1x1 open grid
     * gives one empty path {@code ""}. The grid may be rectangular.
     *
     * <p>Worst case O(4^(rows*cols)) time (every simple path of an open grid), O(rows*cols) space
     * for the marks and recursion.
     *
     * @param grid rows of 0 (wall) and 1 (open), not modified
     * @return the paths, sorted
     * @throws IllegalArgumentException if the grid or its first row is empty, rows differ in
     *                                  length, or a cell is not 0 or 1
     */
    public static List<String> ratInMaze(int[][] grid) {
        if (grid.length == 0 || grid[0].length == 0) {
            throw new IllegalArgumentException("grid must be non-empty");
        }
        int cols = grid[0].length;
        for (int[] row : grid) {
            if (row.length != cols) {
                throw new IllegalArgumentException("grid rows must all have the same length");
            }
            for (int v : row) {
                if (v != 0 && v != 1) {
                    throw new IllegalArgumentException("cells must be 0 or 1, got " + v);
                }
            }
        }
        List<String> out = new ArrayList<>();
        int rows = grid.length;
        if (grid[0][0] == 1 && grid[rows - 1][cols - 1] == 1) {
            walk(grid, 0, 0, new boolean[rows][cols], new StringBuilder(), out);
        }
        Collections.sort(out);
        return out;
    }

    private static void walk(int[][] grid, int r, int c, boolean[][] visited, StringBuilder path, List<String> out) {
        if (r == grid.length - 1 && c == grid[0].length - 1) {
            out.add(path.toString());
            return;
        }
        visited[r][c] = true;
        for (int m = 0; m < MOVE.length; m++) {
            int nr = r + DR[m];
            int nc = c + DC[m];
            if (nr >= 0 && nr < grid.length && nc >= 0 && nc < grid[0].length
                    && grid[nr][nc] == 1 && !visited[nr][nc]) {
                path.append(MOVE[m]);
                walk(grid, nr, nc, visited, path, out);
                path.setLength(path.length() - 1);
            }
        }
        visited[r][c] = false; // unmark: other paths may pass through this cell
    }

    /**
     * Demo of the rat-in-a-maze backtracking search: every path through a 4x4 maze as a string
     * of moves, a blocked maze, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.backtracking.ratinamaze.RatInAMaze}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Rat in a maze ==");
        int[][] maze = {
            {1, 0, 0, 0},
            {1, 1, 0, 1},
            {1, 1, 0, 0},
            {0, 1, 1, 1},
        };
        for (int[] row : maze) {
            StringBuilder line = new StringBuilder("  ");
            for (int cell : row) {
                line.append(cell == 1 ? '.' : '#');
            }
            System.out.println(line);
        }
        // A cell is marked while it is on the current path and unmarked on the way back, so
        // other paths may still use it.
        System.out.println("ratInMaze -> " + ratInMaze(maze));
        System.out.println("ratInMaze(start blocked) -> " + ratInMaze(new int[][] {{0, 1}, {1, 1}}));
        // Edge case: a 1x1 open maze is solved by the empty path.
        List<String> single = ratInMaze(new int[][] {{1}});
        System.out.println("ratInMaze([[1]]) -> " + single.size() + " path, the empty move string \"" + single.get(0) + "\"");
        try {
            ratInMaze(new int[][] {{1, 2}, {1, 1}});
        } catch (IllegalArgumentException e) {
            System.out.println("ratInMaze(cell value 2) -> error: " + e.getMessage());
        }
    }
}
