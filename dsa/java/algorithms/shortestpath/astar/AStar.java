package algorithms.shortestpath.astar;

import java.util.Arrays;
import java.util.PriorityQueue;

/**
 * A* search on a grid: Dijkstra's algorithm that explores cells in order of
 * {@code f = g + h}, the cost so far plus an optimistic estimate of the cost still to go, so it
 * heads toward the goal instead of expanding in all directions.
 *
 * <p>O(RC log RC) time and O(RC) space in the worst case for an R x C grid; with a good heuristic
 * far fewer cells are expanded than by Dijkstra or BFS.
 *
 * @author Animesh Kumar Dubey
 */
public final class AStar {

    /** Moves in expansion order: up, down, left, right (no diagonals), each costing 1. */
    private static final int[][] MOVES = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};

    private AStar() {
        // static helpers only
    }

    /**
     * Number of moves on a shortest 4-directional path from {@code start} to {@code goal}.
     *
     * <p>Heuristic {@code h} = Manhattan distance to the goal. It is <em>admissible</em> (each
     * move changes it by at most 1, so it never overestimates) and <em>consistent</em>
     * ({@code h(a) <= 1 + h(b)} for neighbours a, b). Consistency makes {@code f} non-decreasing
     * along any path, so, exactly as in Dijkstra, the first time a cell is popped with its
     * current best {@code g} that {@code g} is optimal; in particular the first time the goal is
     * popped we have the answer. Like {@code Dijkstra}, the heap uses lazy deletion: improved
     * cells are pushed again and stale entries are skipped. Heap order is
     * {@code (f, h, insertion counter)}: on equal {@code f} prefer cells closer to the goal; the
     * counter only makes the order deterministic and never changes the length.
     *
     * @param grid  equal-length rows of {@code '.'} (open) and {@code '#'} (wall); row 0 first
     * @param start {@code {row, col}}
     * @param goal  {@code {row, col}}
     * @return the number of moves; 0 if {@code start} equals {@code goal} and is open; -1 if
     *         there is no path, including when {@code start} or {@code goal} is a wall
     * @throws IllegalArgumentException  if the grid is empty or ragged, contains a character other
     *                                   than {@code '.'} and {@code '#'}, or a position does not have
     *                                   two coordinates
     * @throws IndexOutOfBoundsException if {@code start} or {@code goal} is outside the grid
     */
    public static int astarGrid(String[] grid, int[] start, int[] goal) {
        checkGrid(grid);
        int rows = grid.length;
        int cols = grid[0].length();
        checkCell(rows, cols, start, "start");
        checkCell(rows, cols, goal, "goal");
        if (isWall(grid, start[0], start[1]) || isWall(grid, goal[0], goal[1])) {
            return -1;
        }
        int[][] best = new int[rows][cols]; // best g found so far
        for (int[] row : best) {
            Arrays.fill(row, Integer.MAX_VALUE);
        }
        // Entries: {f, h, counter, row, col, g}; compared by f, then h, then counter.
        PriorityQueue<int[]> open = new PriorityQueue<>((a, b) -> a[0] != b[0] ? Integer.compare(a[0], b[0])
                : a[1] != b[1] ? Integer.compare(a[1], b[1]) : Integer.compare(a[2], b[2]));
        int counter = 0;
        int h0 = manhattan(start[0], start[1], goal);
        best[start[0]][start[1]] = 0;
        open.add(new int[] {h0, h0, counter++, start[0], start[1], 0});
        while (!open.isEmpty()) {
            int[] entry = open.poll();
            int r = entry[3];
            int c = entry[4];
            int g = entry[5];
            if (g > best[r][c]) {
                continue; // stale: this cell was reached more cheaply since
            }
            if (r == goal[0] && c == goal[1]) {
                return g; // consistent heuristic: the first pop of the goal is optimal
            }
            for (int[] move : MOVES) {
                int nr = r + move[0];
                int nc = c + move[1];
                if (nr < 0 || nr >= rows || nc < 0 || nc >= cols || isWall(grid, nr, nc)) {
                    continue;
                }
                int ng = g + 1;
                if (ng < best[nr][nc]) {
                    best[nr][nc] = ng;
                    int h = manhattan(nr, nc, goal);
                    open.add(new int[] {ng + h, h, counter++, nr, nc, ng});
                }
            }
        }
        return -1; // the open set ran dry: the goal is unreachable
    }

    private static int manhattan(int r, int c, int[] goal) {
        return Math.abs(r - goal[0]) + Math.abs(c - goal[1]);
    }

    private static boolean isWall(String[] grid, int r, int c) {
        return grid[r].charAt(c) == '#';
    }

    private static void checkGrid(String[] grid) {
        if (grid.length == 0 || grid[0].isEmpty()) {
            throw new IllegalArgumentException("the grid must have at least one cell");
        }
        for (String row : grid) {
            if (row.length() != grid[0].length()) {
                throw new IllegalArgumentException("ragged grid: rows must have equal length");
            }
            for (int i = 0; i < row.length(); i++) {
                char ch = row.charAt(i);
                if (ch != '.' && ch != '#') {
                    throw new IllegalArgumentException("grid cells are '.' or '#', got '" + ch + "'");
                }
            }
        }
    }

    private static void checkCell(int rows, int cols, int[] cell, String what) {
        if (cell.length != 2) {
            throw new IllegalArgumentException(what + " must be {row, col}");
        }
        if (cell[0] < 0 || cell[0] >= rows || cell[1] < 0 || cell[1] >= cols) {
            throw new IndexOutOfBoundsException(what + " " + Arrays.toString(cell) + " is outside the "
                    + rows + " x " + cols + " grid");
        }
    }

    /**
     * Demo of A* on a grid: the shortest number of moves around a wall, guided by the Manhattan
     * distance to the goal, plus an unreachable goal, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.shortestpath.astar.AStar}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== A* on a grid ==");
        String[] grid = {
            "....#",
            ".##.#",
            "...#.",
            "#....",
        };
        for (String row : grid) {
            System.out.println("  " + row);
        }
        // The Manhattan distance never overestimates (each move changes it by at most 1), so the
        // first time the goal is popped its distance is optimal.
        System.out.println("astarGrid((0, 0) -> (3, 4)) -> " + astarGrid(grid, new int[] {0, 0}, new int[] {3, 4}) + " moves");
        System.out.println("astarGrid((0, 0) -> (0, 3)) -> " + astarGrid(grid, new int[] {0, 0}, new int[] {0, 3}) + " moves");
        // A wall can never be entered, not even as the goal.
        System.out.println("astarGrid((0, 0) -> (0, 4)) -> " + astarGrid(grid, new int[] {0, 0}, new int[] {0, 4}) + " (the goal is a wall)");
        System.out.println("astarGrid(a 3x3 grid walled in the middle column) -> " + astarGrid(new String[] {".#.", ".#.", ".#."}, new int[] {0, 0}, new int[] {0, 2}) + " (no path)");
        // Edge case: start == goal costs nothing.
        System.out.println("astarGrid((2, 2) -> (2, 2)) -> " + astarGrid(grid, new int[] {2, 2}, new int[] {2, 2}));
        try {
            astarGrid(grid, new int[] {0, 0}, new int[] {9, 9});
        } catch (IndexOutOfBoundsException e) {
            System.out.println("astarGrid(goal (9, 9)) -> error: " + e.getMessage());
        }
    }
}
