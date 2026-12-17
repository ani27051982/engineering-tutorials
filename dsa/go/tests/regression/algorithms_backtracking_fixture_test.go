//go:build regression

// Regression tests: algorithms backtracking fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"encoding/json"
	"fmt"
	"testing"

	"tutorials/dsa/algorithms/backtracking/nqueens"
	"tutorials/dsa/algorithms/backtracking/permutations"
	"tutorials/dsa/algorithms/backtracking/ratinamaze"
	"tutorials/dsa/algorithms/backtracking/subsets"
	"tutorials/dsa/algorithms/backtracking/sudokusolver"
)

// TestMoreFixtureBacktracking runs algorithms/backtracking.json, one section
// per algorithm folder.
func TestMoreFixtureBacktracking(t *testing.T) {
	var f struct {
		NQueens []struct {
			N         int             `json:"n"`
			Count     json.RawMessage `json:"count"`
			Solutions json.RawMessage `json:"solutions"` // absent for n = 7, 8
		} `json:"n_queens"`
		Sudoku []struct {
			Name     string          `json:"name"`
			Grid     [][]int         `json:"grid"`
			Expected json.RawMessage `json:"expected"`
		} `json:"sudoku"`
		Permutations []struct {
			Name     string  `json:"name"`
			Items    []int   `json:"items"`
			Expected [][]int `json:"expected"`
		} `json:"permutations"`
		Subsets []struct {
			Name     string  `json:"name"`
			Items    []int   `json:"items"`
			Expected [][]int `json:"expected"`
		} `json:"subsets"`
		RatInMaze []struct {
			Name     string          `json:"name"`
			Grid     [][]int         `json:"grid"`
			Expected json.RawMessage `json:"expected"`
		} `json:"rat_in_maze"`
	}
	loadFixture(t, "algorithms/backtracking.json", &f)
	if len(f.NQueens) == 0 || len(f.Sudoku) == 0 || len(f.Permutations) == 0 || len(f.Subsets) == 0 || len(f.RatInMaze) == 0 {
		t.Fatal("algorithms/backtracking.json is missing a key")
	}

	for _, c := range f.NQueens {
		t.Run(fmt.Sprintf("n_queens/%d", c.N), func(t *testing.T) {
			count, err := nqueens.NQueensCount(c.N)
			moreCheck(t, "NQueensCount", count, err, c.Count)
			if c.Solutions != nil {
				sols, err := nqueens.NQueensSolutions(c.N)
				moreCheck(t, "NQueensSolutions", sols, err, c.Solutions)
			}
		})
	}
	for _, c := range f.Sudoku {
		t.Run("sudoku/"+c.Name, func(t *testing.T) {
			got, err := sudokusolver.SudokuSolve(c.Grid)
			moreCheck(t, "SudokuSolve", got, err, c.Expected)
		})
	}
	for _, c := range f.Permutations {
		t.Run("permutations/"+c.Name, func(t *testing.T) {
			assertJSONEqual(t, "Permutations", permutations.Permutations(c.Items), c.Expected)
		})
	}
	for _, c := range f.Subsets {
		t.Run("subsets/"+c.Name, func(t *testing.T) {
			assertJSONEqual(t, "Subsets", subsets.Subsets(c.Items), c.Expected)
		})
	}
	for _, c := range f.RatInMaze {
		t.Run("rat_in_maze/"+c.Name, func(t *testing.T) {
			got, err := ratinamaze.RatInMaze(c.Grid)
			moreCheck(t, "RatInMaze", got, err, c.Expected)
		})
	}
}
