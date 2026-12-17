// Package astar implements A* search for the shortest path on a grid with
// walls, using the Manhattan distance as heuristic.
//
// Author: Animesh Kumar Dubey
package astar

import (
	"container/heap"
	"errors"
	"fmt"
)

// Sentinel errors. They are wrapped with details; test with errors.Is.
var (
	// ErrEmptyGrid is returned for a grid with no rows or no columns.
	ErrEmptyGrid = errors.New("empty grid")
	// ErrRaggedGrid is returned when the rows have different lengths.
	ErrRaggedGrid = errors.New("grid rows have different lengths")
	// ErrBadCell is returned for a character other than '.' or '#'.
	ErrBadCell = errors.New("grid cell must be '.' or '#'")
	// ErrOutOfBounds is returned when start or goal lies outside the grid.
	ErrOutOfBounds = errors.New("cell outside the grid")
)

// Open and Wall are the two cell characters a grid may contain.
const (
	Open = '.'
	Wall = '#'
)

// moves are the four neighbours, expanded in this order: up, down, left,
// right. Each move costs 1; there are no diagonals.
var moves = [4][2]int{{-1, 0}, {1, 0}, {0, -1}, {0, 1}}

// AStarGrid returns the number of moves on a shortest path from start to goal
// ([row, col], row 0 is grid[0]), or -1 when there is no path. A start or goal
// on a wall has no path (-1, not an error); start == goal on an open cell is 0.
//
// A* is Dijkstra with a sense of direction. Each entry in the priority queue
// is ordered by f = g + h, where g is the number of moves so far and h is the
// Manhattan distance |dr| + |dc| to the goal. On a 4-neighbour grid with unit
// moves h never overestimates (admissible) and drops by at most 1 per move
// (consistent). With a consistent heuristic the first time the goal is popped
// its g is optimal, so the search can stop there, usually long before it has
// explored the whole grid. Ties on f are broken by smaller h (closer to the
// goal), then by insertion order; tie-breaks change the explored cells but
// never the returned length.
//
// Like the repo's Dijkstra, it pushes duplicates instead of decreasing keys
// and skips "stale" entries whose g is worse than the best known for that cell.
//
// Errors: ErrEmptyGrid, ErrRaggedGrid, ErrBadCell, ErrOutOfBounds (all
// wrapped).
//
// Complexity: O(RC log(RC)) time and O(RC) space for an R x C grid in the
// worst case (no better than Dijkstra when the heuristic does not help).
func AStarGrid(grid []string, start, goal [2]int) (int, error) {
	if err := validate(grid, start, goal); err != nil {
		return 0, err
	}
	rows, cols := len(grid), len(grid[0])
	if grid[start[0]][start[1]] == Wall || grid[goal[0]][goal[1]] == Wall {
		return -1, nil
	}
	h := func(r, c int) int { return abs(r-goal[0]) + abs(c-goal[1]) }

	best := make([]int, rows*cols) // best[r*cols+c] = smallest g pushed for the cell
	for i := range best {
		best[i] = -1 // not reached yet
	}
	best[start[0]*cols+start[1]] = 0
	pq := &nodeHeap{{f: h(start[0], start[1]), h: h(start[0], start[1]), r: start[0], c: start[1]}}
	counter := 0
	for pq.Len() > 0 {
		cur := heap.Pop(pq).(node)
		if cur.g > best[cur.r*cols+cur.c] {
			continue // stale: a shorter route to this cell was pushed later
		}
		if cur.r == goal[0] && cur.c == goal[1] {
			return cur.g, nil
		}
		for _, m := range moves {
			nr, nc := cur.r+m[0], cur.c+m[1]
			if nr < 0 || nr >= rows || nc < 0 || nc >= cols || grid[nr][nc] != Open {
				continue
			}
			g, cell := cur.g+1, nr*cols+nc
			if best[cell] == -1 || g < best[cell] {
				best[cell] = g
				counter++
				heap.Push(pq, node{f: g + h(nr, nc), h: h(nr, nc), seq: counter, g: g, r: nr, c: nc})
			}
		}
	}
	return -1, nil
}

// validate checks the grid shape, its characters and both endpoints.
func validate(grid []string, start, goal [2]int) error {
	if len(grid) == 0 || len(grid[0]) == 0 {
		return ErrEmptyGrid
	}
	for r, row := range grid {
		if len(row) != len(grid[0]) {
			return fmt.Errorf("%w: row %d has length %d, row 0 has %d", ErrRaggedGrid, r, len(row), len(grid[0]))
		}
		for c := 0; c < len(row); c++ {
			if row[c] != Open && row[c] != Wall {
				return fmt.Errorf("%w: %q at (%d, %d)", ErrBadCell, row[c], r, c)
			}
		}
	}
	for _, p := range [2][2]int{start, goal} {
		if p[0] < 0 || p[0] >= len(grid) || p[1] < 0 || p[1] >= len(grid[0]) {
			return fmt.Errorf("%w: %v in a %dx%d grid", ErrOutOfBounds, p, len(grid), len(grid[0]))
		}
	}
	return nil
}

func abs(x int) int {
	if x < 0 {
		return -x
	}
	return x
}

// node is a priority-queue entry: cell (r, c) reached with g moves.
type node struct {
	f, h, seq int // priority: f, then h, then insertion order
	g, r, c   int
}

// nodeHeap is a binary min-heap of nodes for container/heap.
type nodeHeap []node

func (q nodeHeap) Len() int { return len(q) }
func (q nodeHeap) Less(i, j int) bool {
	if q[i].f != q[j].f {
		return q[i].f < q[j].f
	}
	if q[i].h != q[j].h {
		return q[i].h < q[j].h
	}
	return q[i].seq < q[j].seq
}
func (q nodeHeap) Swap(i, j int) { q[i], q[j] = q[j], q[i] }
func (q *nodeHeap) Push(x any)   { *q = append(*q, x.(node)) }
func (q *nodeHeap) Pop() any {
	old := *q
	last := old[len(old)-1]
	*q = old[:len(old)-1]
	return last
}
