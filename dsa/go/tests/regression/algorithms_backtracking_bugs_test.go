//go:build regression

// Regression tests: algorithms backtracking bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"errors"
	"testing"

	"tutorials/dsa/algorithms/backtracking/nqueens"
	"tutorials/dsa/algorithms/backtracking/permutations"
	"tutorials/dsa/algorithms/backtracking/ratinamaze"
	"tutorials/dsa/algorithms/backtracking/subsets"
	"tutorials/dsa/algorithms/backtracking/sudokusolver"
)

// Named bug regressions for the backtracking lessons.

// Bug: checking only one diagonal direction accepts attacking queens, which
// inflates the counts.
func TestMoreNQueensChecksBothDiagonals(t *testing.T) {
	for n, want := range map[int]int{4: 2, 6: 4, 8: 92} {
		if got, err := nqueens.NQueensCount(n); err != nil || got != want {
			t.Errorf("NQueensCount(%d) = %d, %v; want %d", n, got, err, want)
		}
	}
}

// Bug: n = 2 or 3 returns a partial board instead of no solution.
func TestMoreNQueensUnsolvableBoardsHaveNoSolutions(t *testing.T) {
	for _, n := range []int{2, 3} {
		got, err := nqueens.NQueensSolutions(n)
		if err != nil || got == nil || len(got) != 0 {
			t.Errorf("NQueensSolutions(%d) = %v, %v; want []", n, got, err)
		}
	}
}

// Bug: accepting a grid whose givens already clash.
func TestMoreSudokuRejectsClashingGivens(t *testing.T) {
	grid := make([][]int, 9)
	for i := range grid {
		grid[i] = make([]int, 9)
	}
	grid[0][0], grid[0][8] = 4, 4 // same row
	if _, err := sudokusolver.SudokuSolve(grid); !errors.Is(err, sudokusolver.ErrClashingGivens) {
		t.Errorf("error = %v, want ErrClashingGivens", err)
	}
}

// Bug: swap-based generation gives a different order.
func TestMorePermutationsFollowIndexOrderNotSwaps(t *testing.T) {
	got := permutations.Permutations([]int{1, 2, 3})
	// Swap-based generation would end with [3 2 1], [3 1 2].
	assertJSONEqual(t, "Permutations", got, [][]int{{1, 2, 3}, {1, 3, 2}, {2, 1, 3}, {2, 3, 1}, {3, 1, 2}, {3, 2, 1}})
}

// Bug: appending the live `current` slice: every subset ends up the same.
func TestMoreSubsetsAppendCopiesNotTheLiveSlice(t *testing.T) {
	assertJSONEqual(t, "Subsets", subsets.Subsets([]int{1, 2, 3}),
		[][]int{{}, {1}, {1, 2}, {1, 2, 3}, {1, 3}, {2}, {2, 3}, {3}})
}

// Bug: forgetting to unmark a cell on the way back loses paths; an open 3x3
// grid has 12 simple paths.
func TestMoreRatInMazeUnmarksCellsWhenBacktracking(t *testing.T) {
	got, err := ratinamaze.RatInMaze([][]int{{1, 1, 1}, {1, 1, 1}, {1, 1, 1}})
	if err != nil || len(got) != 12 {
		t.Errorf("got %d paths, %v; want 12", len(got), err)
	}
}

// Bug: only moving down and right misses mazes that need U or L.
func TestMoreRatInMazeMovesInAllFourDirections(t *testing.T) {
	got, err := ratinamaze.RatInMaze([][]int{
		{1, 1, 1},
		{0, 0, 1},
		{1, 1, 1},
		{1, 0, 0},
		{1, 1, 1},
	})
	assertJSONEqual(t, "RatInMaze", got, []string{"RRDDLLDDRR"})
	if err != nil {
		t.Error(err)
	}
}
