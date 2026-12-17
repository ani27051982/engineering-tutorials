//go:build regression

// Regression tests: algorithms shortestpath bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"errors"
	"testing"

	"tutorials/dsa/algorithms/shortestpath/astar"
	"tutorials/dsa/algorithms/shortestpath/bellmanford"
	"tutorials/dsa/algorithms/shortestpath/dijkstra"
	"tutorials/dsa/algorithms/shortestpath/floydwarshall"
)

// Named bug tests for the shortest-path lessons.

// 32-bit distances overflow at 3*10^9.
func TestCoreDijkstraDistancesAbove32Bits(t *testing.T) {
	edges := [][]int{{0, 1, 1_000_000_000}, {1, 2, 1_000_000_000}, {2, 3, 1_000_000_000}}
	dist, err := dijkstra.Dijkstra(4, edges, true, 0)
	if err != nil || dist[3] != 3_000_000_000 {
		t.Fatalf("Dijkstra = %v, %v", dist, err)
	}
}

// Dijkstra's greedy step is wrong with negative weights, so it must refuse
// them instead of returning a wrong answer.
func TestCoreDijkstraRejectsNegativeWeights(t *testing.T) {
	if _, err := dijkstra.Dijkstra(3, [][]int{{0, 1, 2}, {1, 2, -1}}, true, 0); !errors.Is(err, dijkstra.ErrNegativeWeight) {
		t.Fatalf("error = %v, want ErrNegativeWeight", err)
	}
}

// Relaxing from an unreachable vertex turns "infinity + negative weight" into
// a finite distance and reports an unreachable negative cycle.
func TestCoreBellmanFordDoesNotRelaxFromUnreachableVertex(t *testing.T) {
	dist, err := bellmanford.BellmanFord(4, [][]int{{0, 1, 1}, {2, 3, -1}, {3, 2, -1}}, true, 0)
	if err != nil {
		t.Fatalf("unreachable negative cycle reported: %v", err)
	}
	assertJSONEqual(t, "BellmanFord", dist, []any{0, 1, nil, nil})
}

// One relaxation pass is only enough when edges happen to be in path order.
func TestCoreBellmanFordRunsSeveralPasses(t *testing.T) {
	dist, err := bellmanford.BellmanFord(5, [][]int{{3, 4, 1}, {2, 3, 1}, {1, 2, 1}, {0, 1, 1}}, true, 0)
	if err != nil {
		t.Fatal(err)
	}
	assertJSONEqual(t, "BellmanFord", dist, []int{0, 1, 2, 3, 4})
}

// A negative undirected edge can be walked back and forth forever.
func TestCoreBellmanFordUndirectedNegativeEdgeIsNegativeCycle(t *testing.T) {
	if _, err := bellmanford.BellmanFord(3, [][]int{{0, 1, 2}, {1, 2, -1}}, false, 0); !errors.Is(err, bellmanford.ErrNegativeCycle) {
		t.Fatalf("error = %v, want ErrNegativeCycle", err)
	}
	if _, err := floydwarshall.FloydWarshall(2, [][]int{{0, 1, -1}}, false); !errors.Is(err, floydwarshall.ErrNegativeCycle) {
		t.Fatalf("Floyd-Warshall error = %v, want ErrNegativeCycle", err)
	}
}

// With k as the innermost loop, d[0][3] stays at the direct 10 because
// d[1][3] is not known yet when pair (0, 3) is finalised.
func TestCoreFloydWarshallKLoopOutermost(t *testing.T) {
	edges := [][]int{{0, 1, 5}, {0, 3, 10}, {1, 2, 3}, {2, 3, 1}}
	dist, err := floydwarshall.FloydWarshall(4, edges, true)
	if err != nil {
		t.Fatal(err)
	}
	if dist[0][3] == nil || *dist[0][3] != 9 {
		t.Fatalf("d[0][3] = %v, want 9", dist[0][3])
	}
}

// Closing a cell when it is first pushed, or a heuristic that overestimates,
// makes A* return a longer path when the straight line runs into a dead end.
func TestCoreAStarFindsShortestPathPastDeadEnd(t *testing.T) {
	grid := []string{".......", "..###..", "....#..", "..###..", "......."}
	if got, err := astar.AStarGrid(grid, [2]int{2, 3}, [2]int{2, 5}); err != nil || got != 10 {
		t.Fatalf("AStarGrid = %d, %v; want 10", got, err)
	}
	corridor := []string{".#...", ".#.#.", ".#.#.", "...#."}
	if got, err := astar.AStarGrid(corridor, [2]int{0, 0}, [2]int{0, 4}); err != nil || got != 10 {
		t.Fatalf("corridor: %d, %v; want 10", got, err)
	}
}
