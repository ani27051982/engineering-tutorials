// Unit tests for astar.go in the astar package.
//
// Author: Animesh Kumar Dubey

package astar

import (
	"errors"
	"math/rand"
	"testing"
)

func TestAStarGrid(t *testing.T) {
	tests := []struct {
		name        string
		grid        []string
		start, goal [2]int
		want        int
	}{
		{"open 3x3", []string{"...", "...", "..."}, [2]int{0, 0}, [2]int{2, 2}, 4},
		{"detour around a wall", []string{"....", ".##.", ".#..", "...."}, [2]int{0, 0}, [2]int{2, 2}, 6},
		{"no path", []string{".#.", ".#.", ".#."}, [2]int{0, 0}, [2]int{0, 2}, -1},
		{"start equals goal", []string{".."}, [2]int{0, 1}, [2]int{0, 1}, 0},
		{"goal on a wall", []string{"..", ".#"}, [2]int{0, 0}, [2]int{1, 1}, -1},
		{"start on a wall", []string{"#.", ".."}, [2]int{0, 0}, [2]int{1, 1}, -1},
		{"heuristic points into a dead end", []string{".......", "..###..", "....#..", "..###..", "......."}, [2]int{2, 3}, [2]int{2, 5}, 10},
	}
	for _, tc := range tests {
		got, err := AStarGrid(tc.grid, tc.start, tc.goal)
		if err != nil || got != tc.want {
			t.Errorf("%s: got (%d, %v), want %d", tc.name, got, err, tc.want)
		}
	}
}

func TestErrors(t *testing.T) {
	ok := []string{"..", ".."}
	tests := []struct {
		name        string
		grid        []string
		start, goal [2]int
		want        error
	}{
		{"empty grid", nil, [2]int{0, 0}, [2]int{0, 0}, ErrEmptyGrid},
		{"empty row", []string{""}, [2]int{0, 0}, [2]int{0, 0}, ErrEmptyGrid},
		{"ragged", []string{"..", "."}, [2]int{0, 0}, [2]int{0, 0}, ErrRaggedGrid},
		{"bad character", []string{".x"}, [2]int{0, 0}, [2]int{0, 0}, ErrBadCell},
		{"start out of bounds", ok, [2]int{2, 0}, [2]int{0, 0}, ErrOutOfBounds},
		{"goal out of bounds", ok, [2]int{0, 0}, [2]int{0, -1}, ErrOutOfBounds},
	}
	for _, tc := range tests {
		if _, err := AStarGrid(tc.grid, tc.start, tc.goal); !errors.Is(err, tc.want) {
			t.Errorf("%s: error = %v, want %v", tc.name, err, tc.want)
		}
	}
}

// bfsGrid is plain BFS, the reference answer for unit-cost grids.
func bfsGrid(grid []string, start, goal [2]int) int {
	if grid[start[0]][start[1]] == Wall || grid[goal[0]][goal[1]] == Wall {
		return -1
	}
	rows, cols := len(grid), len(grid[0])
	dist := map[[2]int]int{start: 0}
	queue := [][2]int{start}
	for len(queue) > 0 {
		p := queue[0]
		queue = queue[1:]
		if p == goal {
			return dist[p]
		}
		for _, m := range moves {
			q := [2]int{p[0] + m[0], p[1] + m[1]}
			if q[0] < 0 || q[0] >= rows || q[1] < 0 || q[1] >= cols || grid[q[0]][q[1]] == Wall {
				continue
			}
			if _, seen := dist[q]; !seen {
				dist[q] = dist[p] + 1
				queue = append(queue, q)
			}
		}
	}
	return -1
}

func TestAgreesWithBFSOnRandomMazes(t *testing.T) {
	rng := rand.New(rand.NewSource(9))
	for trial := 0; trial < 300; trial++ {
		rows, cols := 1+rng.Intn(9), 1+rng.Intn(9)
		grid := make([]string, rows)
		for r := range grid {
			b := make([]byte, cols)
			for c := range b {
				b[c] = Open
				if rng.Intn(10) < 3 {
					b[c] = Wall
				}
			}
			grid[r] = string(b)
		}
		start := [2]int{rng.Intn(rows), rng.Intn(cols)}
		goal := [2]int{rng.Intn(rows), rng.Intn(cols)}
		got, err := AStarGrid(grid, start, goal)
		if want := bfsGrid(grid, start, goal); err != nil || got != want {
			t.Fatalf("grid %q %v->%v: A* = %d (%v), BFS = %d", grid, start, goal, got, err, want)
		}
	}
}
